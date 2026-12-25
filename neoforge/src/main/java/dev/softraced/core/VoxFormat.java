package dev.softraced.core;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Bounded reader/writer for the public MagicaVoxel .vox chunk format. Reads the first model. */
public final class VoxFormat {
    private static final int VOX_MAGIC = 0x20584F56; // "VOX "
    private static final int MAIN_ID = 0x4E49414D;    // "MAIN"
    private static final int SIZE_ID = 0x455A4953;    // "SIZE"
    private static final int XYZI_ID = 0x495A5958;    // "XYZI"
    private static final int RGBA_ID = 0x41424752;    // "RGBA"
    // The file format stores coordinates as unsigned bytes; scene export can use 255-block sides.
    // Custom block-model import applies the stricter 32-block limit in VoxPackReader/VoxModel.cellCounts.
    private static final int MAX_VOX_DIMENSION = 256;
    private static final int MAX_VOXELS = MAX_VOX_DIMENSION * MAX_VOX_DIMENSION * MAX_VOX_DIMENSION;

    private VoxFormat() {}

    public static VoxModel read(byte[] data) {
        if (data == null || data.length < 20) throw new IllegalArgumentException("truncated .vox file");
        ByteBuffer input = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if (input.getInt() != VOX_MAGIC) throw new IllegalArgumentException("not a .vox file");
        int version = input.getInt();
        if (version <= 0) throw new IllegalArgumentException("invalid .vox version");

        int mainId = input.getInt();
        int mainContentBytes = input.getInt();
        int mainChildrenBytes = input.getInt();
        if (mainId != MAIN_ID || mainContentBytes != 0 || mainChildrenBytes < 0)
            throw new IllegalArgumentException("invalid .vox MAIN chunk");
        long mainEndLong = (long) input.position() + mainChildrenBytes;
        if (mainEndLong != data.length)
            throw new IllegalArgumentException("MAIN chunk length does not match the .vox file");
        int mainEnd = (int) mainEndLong;

        VoxModel model = new VoxModel();
        boolean gotSize = false;
        boolean gotVoxels = false;
        int[] occupied = null;

        while (input.position() < mainEnd) {
            if (mainEnd - input.position() < 12)
                throw new IllegalArgumentException("truncated .vox chunk header");
            int chunkId = input.getInt();
            int contentBytes = input.getInt();
            int childrenBytes = input.getInt();
            if (contentBytes < 0 || childrenBytes < 0)
                throw new IllegalArgumentException("negative .vox chunk length");

            long contentEndLong = (long) input.position() + contentBytes;
            long chunkEndLong = contentEndLong + childrenBytes;
            if (contentEndLong > mainEnd || chunkEndLong > mainEnd)
                throw new IllegalArgumentException("chunk exceeds MAIN boundary");
            int contentEnd = (int) contentEndLong;
            int chunkEnd = (int) chunkEndLong;
            ByteBuffer content = input.slice().order(ByteOrder.LITTLE_ENDIAN);
            content.limit(contentBytes);

            if (chunkId == SIZE_ID && !gotSize) {
                if (contentBytes != 12)
                    throw new IllegalArgumentException("SIZE chunk must contain exactly three dimensions");
                model.sizeX = content.getInt();
                model.sizeY = content.getInt();
                model.sizeZ = content.getInt();
                if (model.sizeX < 1 || model.sizeY < 1 || model.sizeZ < 1
                        || model.sizeX > MAX_VOX_DIMENSION || model.sizeY > MAX_VOX_DIMENSION
                        || model.sizeZ > MAX_VOX_DIMENSION)
                    throw new IllegalArgumentException("unsupported .vox dimensions "
                            + model.sizeX + "x" + model.sizeY + "x" + model.sizeZ);
                occupied = new int[(model.sizeX * model.sizeY * model.sizeZ + 31) >>> 5];
                gotSize = true;
            } else if (chunkId == XYZI_ID && !gotVoxels) {
                if (!gotSize) throw new IllegalArgumentException("XYZI chunk appears before SIZE");
                if (contentBytes < 4) throw new IllegalArgumentException("truncated XYZI chunk");
                int count = content.getInt();
                if (count < 0 || count > MAX_VOXELS || 4L + 4L * count != contentBytes)
                    throw new IllegalArgumentException("invalid XYZI voxel count or chunk length");
                for (int i = 0; i < count; i++) {
                    int x = content.get() & 255;
                    int y = content.get() & 255;
                    int z = content.get() & 255;
                    int colorIndex = content.get() & 255;
                    if (x >= model.sizeX || y >= model.sizeY || z >= model.sizeZ)
                        throw new IllegalArgumentException("XYZI voxel lies outside SIZE dimensions");
                    if (colorIndex == 0)
                        throw new IllegalArgumentException("XYZI color index 0 is reserved");
                    int bit = (z * model.sizeY + y) * model.sizeX + x;
                    int word = bit >>> 5;
                    int mask = 1 << (bit & 31);
                    if ((occupied[word] & mask) != 0)
                        throw new IllegalArgumentException("duplicate XYZI voxel coordinate");
                    occupied[word] |= mask;
                    model.voxels.add(new int[]{x, y, z, colorIndex});
                }
                gotVoxels = true;
            } else if (chunkId == RGBA_ID) {
                if (contentBytes != 1024)
                    throw new IllegalArgumentException("RGBA chunk must contain 256 colors");
                for (int i = 0; i < 256; i++) model.palette[i] = content.getInt();
            }

            // MAIN's direct children are parsed as a flat chunk list. Unknown chunk
            // payloads and their nested children are skipped using their declared bounds.
            input.position(chunkEnd);
            if (input.position() < contentEnd)
                throw new IllegalArgumentException("invalid .vox chunk cursor");
        }

        if (!gotSize || !gotVoxels) throw new IllegalArgumentException(".vox has no valid SIZE/XYZI model");
        return model;
    }

    public static byte[] write(VoxModel model) {
        validateModel(model);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        chunk(body, "SIZE", le(model.sizeX, model.sizeY, model.sizeZ));
        ByteBuffer xyzi = ByteBuffer.allocate(4 + 4 * model.voxels.size()).order(ByteOrder.LITTLE_ENDIAN);
        xyzi.putInt(model.voxels.size());
        for (int[] voxel : model.voxels) {
            xyzi.put((byte) voxel[0]).put((byte) voxel[1]).put((byte) voxel[2]).put((byte) voxel[3]);
        }
        chunk(body, "XYZI", xyzi.array());
        ByteBuffer rgba = ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 256; i++) rgba.putInt(model.palette[i]);
        chunk(body, "RGBA", rgba.array());

        ByteBuffer output = ByteBuffer.allocate(20 + body.size()).order(ByteOrder.LITTLE_ENDIAN);
        output.putInt(VOX_MAGIC).putInt(150);
        output.putInt(MAIN_ID).putInt(0).putInt(body.size());
        output.put(body.toByteArray());
        return output.array();
    }

    private static void validateModel(VoxModel model) {
        if (model == null) throw new IllegalArgumentException("model is null");
        if (model.sizeX < 1 || model.sizeY < 1 || model.sizeZ < 1
                || model.sizeX > MAX_VOX_DIMENSION || model.sizeY > MAX_VOX_DIMENSION
                || model.sizeZ > MAX_VOX_DIMENSION)
            throw new IllegalArgumentException("unsupported .vox dimensions");
        if (model.palette == null || model.palette.length < 256)
            throw new IllegalArgumentException(".vox palette must contain 256 colors");
        if (model.voxels == null || model.voxels.size() > MAX_VOXELS)
            throw new IllegalArgumentException("invalid .vox voxel count");
        boolean[] occupied = new boolean[model.sizeX * model.sizeY * model.sizeZ];
        for (int[] voxel : model.voxels) {
            if (voxel == null || voxel.length < 4)
                throw new IllegalArgumentException("invalid .vox voxel record");
            int x = voxel[0], y = voxel[1], z = voxel[2], colorIndex = voxel[3];
            if (x < 0 || x >= model.sizeX || y < 0 || y >= model.sizeY || z < 0 || z >= model.sizeZ)
                throw new IllegalArgumentException("voxel lies outside model dimensions");
            if (colorIndex < 1 || colorIndex > 255)
                throw new IllegalArgumentException("voxel color index must be in 1..255");
            int index = (z * model.sizeY + y) * model.sizeX + x;
            if (occupied[index]) throw new IllegalArgumentException("duplicate voxel coordinate");
            occupied[index] = true;
        }
    }

    private static byte[] le(int... values) {
        ByteBuffer buffer = ByteBuffer.allocate(4 * values.length).order(ByteOrder.LITTLE_ENDIAN);
        for (int value : values) buffer.putInt(value);
        return buffer.array();
    }

    private static void chunk(ByteArrayOutputStream output, String id, byte[] content) {
        ByteBuffer header = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        header.put(id.getBytes(StandardCharsets.US_ASCII)).putInt(content.length).putInt(0);
        output.writeBytes(header.array());
        output.writeBytes(content);
    }
}
