package dev.softraced.forge;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL31C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL44C;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.Path;

/**
 * The only code that touches Oculus (Iris for Forge). Everything is reflective, so Softraced has no compile-time dependency
 * on Oculus and Iris' own (un-obfuscated) class names keep working in the production Forge environment. Member names were read
 * from the real oculus-mc1.20.1-1.8.0.jar:
 *   net.irisshaders.iris.Iris.getPipelineManager()               static -> PipelineManager
 *   PipelineManager.getPipelineNullable()                         -> WorldRenderingPipeline
 *   IrisRenderingPipeline.shaderStorageBufferHolder               private field (no getter in 1.8.0)
 *   ShaderStorageBufferHolder.getBufferIndex(int)                 -> GL buffer id (throws if the pack did not declare it)
 *   Iris.getCurrentPackName() / Iris.getShaderpacksDirectory()    static
 * Uploads use plain OpenGL (GL15 bind + glBufferSubData on GL_SHADER_STORAGE_BUFFER) on the render thread.
 */
final class OculusBridge {
    private OculusBridge() {}

    private static Class<?> irisClass, pipelineClass;
    private static Method getPipelineManager, getPipelineNullable, getBufferIndex, getCurrentPackName, getShaderpacksDirectory;
    private static Field holderField;
    private static boolean resolved, available;
    private static int stagingBuffer;
    private static long stagingCapacity;
    private static boolean reportedImmutableFallback;

    private static synchronized void resolve() {
        if (resolved) return;
        resolved = true;
        try {
            irisClass = Class.forName("net.irisshaders.iris.Iris");
            getPipelineManager = irisClass.getMethod("getPipelineManager");
            getPipelineNullable = Class.forName("net.irisshaders.iris.pipeline.PipelineManager").getMethod("getPipelineNullable");
            pipelineClass = Class.forName("net.irisshaders.iris.pipeline.IrisRenderingPipeline");
            holderField = pipelineClass.getDeclaredField("shaderStorageBufferHolder");
            holderField.setAccessible(true);
            getBufferIndex = Class.forName("net.irisshaders.iris.gl.buffer.ShaderStorageBufferHolder").getMethod("getBufferIndex", int.class);
            getCurrentPackName = irisClass.getMethod("getCurrentPackName");
            getShaderpacksDirectory = irisClass.getMethod("getShaderpacksDirectory");
            available = true;
        } catch (Throwable t) {
            SoftracedForge.LOGGER.error("Softraced: Oculus/Iris API not as expected - disabled", t);
        }
    }

    static boolean available() { resolve(); return available; }

    /** The pack's SSBO holder object, or null (no shader pack active / pack declares no bufferObjects). */
    static Object holder() {
        resolve();
        if (!available) return null;
        try {
            Object pipeline = getPipelineNullable.invoke(getPipelineManager.invoke(null));
            return pipeline != null && pipelineClass.isInstance(pipeline) ? holderField.get(pipeline) : null;
        } catch (Throwable t) { return null; }
    }

    /** GL buffer id of pack SSBO {@code index}, or -1 if the pack does not declare it. */
    static int bufferId(Object holder, int index) {
        try { return (Integer) getBufferIndex.invoke(holder, index); } catch (Throwable t) { return -1; }
    }

    static long bufferSize(int id) {
        int previous = GL11C.glGetInteger(GL43C.GL_SHADER_STORAGE_BUFFER_BINDING);
        try {
            GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, id);
            return GL15C.glGetBufferParameteri(GL43C.GL_SHADER_STORAGE_BUFFER, GL15C.GL_BUFFER_SIZE);
        } finally {
            GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, previous);
        }
    }

    static void write(int id, ByteBuffer data) { writeRange(id, 0L, data); }

    static void writeRange(int id, long offset, ByteBuffer data) {
        if (id <= 0 || offset < 0L || data == null || data.remaining() <= 0)
            throw new IllegalArgumentException("invalid SSBO range");
        int bytes = data.remaining();
        int previousSsbo = GL11C.glGetInteger(GL43C.GL_SHADER_STORAGE_BUFFER_BINDING);
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, id);
        boolean immutable;
        int storageFlags;
        try {
            long capacity = GL15C.glGetBufferParameteri(GL43C.GL_SHADER_STORAGE_BUFFER, GL15C.GL_BUFFER_SIZE);
            if (offset > capacity || bytes > capacity - offset)
                throw new IllegalArgumentException("SSBO " + id + " write [" + offset + ", " + (offset + bytes)
                        + ") exceeds allocated size " + capacity);
            boolean supportsImmutableStorage = GL.getCapabilities().OpenGL44
                    || GL.getCapabilities().GL_ARB_buffer_storage;
            immutable = supportsImmutableStorage && GL15C.glGetBufferParameteri(GL43C.GL_SHADER_STORAGE_BUFFER,
                    GL44C.GL_BUFFER_IMMUTABLE_STORAGE) != 0;
            storageFlags = immutable ? GL15C.glGetBufferParameteri(GL43C.GL_SHADER_STORAGE_BUFFER,
                    GL44C.GL_BUFFER_STORAGE_FLAGS) : GL44C.GL_DYNAMIC_STORAGE_BIT;
            if (!immutable || (storageFlags & GL44C.GL_DYNAMIC_STORAGE_BIT) != 0) {
                GL15C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, offset, data);
                return;
            }
        } finally {
            GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, previousSsbo);
        }

        // Iris can allocate immutable SSBO storage without DYNAMIC_STORAGE_BIT.
        // glBufferSubData is illegal for that storage; a server-side buffer copy remains legal.
        int previousCopyRead = GL11C.glGetInteger(GL31C.GL_COPY_READ_BUFFER);
        int previousCopyWrite = GL11C.glGetInteger(GL31C.GL_COPY_WRITE_BUFFER);
        try {
            if (stagingBuffer == 0 || !GL15C.glIsBuffer(stagingBuffer)) {
                stagingBuffer = GL15C.glGenBuffers();
                stagingCapacity = 0L;
            }
            if (stagingBuffer == 0) throw new IllegalStateException("could not allocate Softraced SSBO staging buffer");
            GL15C.glBindBuffer(GL31C.GL_COPY_READ_BUFFER, stagingBuffer);
            if (bytes > stagingCapacity) {
                long nextCapacity = Math.max(4096L, stagingCapacity);
                while (nextCapacity < bytes) {
                    long doubled = nextCapacity > Long.MAX_VALUE / 2L ? bytes : nextCapacity * 2L;
                    nextCapacity = Math.max(bytes, doubled);
                }
                GL15C.glBufferData(GL31C.GL_COPY_READ_BUFFER, nextCapacity, GL15C.GL_STREAM_DRAW);
                stagingCapacity = nextCapacity;
            }
            GL15C.glBufferSubData(GL31C.GL_COPY_READ_BUFFER, 0L, data.duplicate());
            GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, id);
            GL31C.glCopyBufferSubData(GL31C.GL_COPY_READ_BUFFER, GL31C.GL_COPY_WRITE_BUFFER, 0L, offset, bytes);
        } finally {
            GL15C.glBindBuffer(GL31C.GL_COPY_READ_BUFFER, previousCopyRead);
            GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, previousCopyWrite);
        }
        if (!reportedImmutableFallback) {
            reportedImmutableFallback = true;
            SoftracedForge.LOGGER.info("Iris exposes immutable SSBO storage without dynamic-update permission; using a staging-buffer copy path.");
        }
    }

    static String currentPackName() {
        resolve();
        try {
            String name = available ? (String) getCurrentPackName.invoke(null) : null;
            return dev.softraced.core.PackOptions.normalizePackName(name);
        } catch (Throwable t) { return null; }
    }

    static Path shaderpacksDirectory() {
        resolve();
        try { return available ? (Path) getShaderpacksDirectory.invoke(null) : null; } catch (Throwable t) { return null; }
    }
}
