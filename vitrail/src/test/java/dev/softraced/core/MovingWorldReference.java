package dev.softraced.core;

import java.util.List;

/** Offline regression checks for MovingWorldFrame and MovingWorldTracker. */
public final class MovingWorldReference {
    private MovingWorldReference() {}

    public static void run() {
        double s = Math.sqrt(0.5);
        MovingWorldFrame rotated = new MovingWorldFrame("vs:ship/42", "minecraft:overworld", 10.0, 20.0, -5.0,
                0.0, s, 0.0, s, 1L); // +90 deg around +Y
        double[] world = rotated.localToWorld(1.0, 2.0, 0.0);
        checkClose(world, 10.0, 22.0, -6.0, "90-degree Y rotation + translation localToWorld");
        double[] local = rotated.worldToLocal(world[0], world[1], world[2]);
        checkClose(local, 1.0, 2.0, 0.0, "worldToLocal inverts localToWorld");
        double[] worldDir = rotated.localDirectionToWorld(1.0, 0.0, 0.0);
        checkClose(worldDir, 0.0, 0.0, -1.0, "localDirectionToWorld rotates without translation");
        double[] localDir = rotated.worldDirectionToLocal(worldDir[0], worldDir[1], worldDir[2]);
        checkClose(localDir, 1.0, 0.0, 0.0, "worldDirectionToLocal inverts localDirectionToWorld");

        // Double-cover antipodal quaternion (-q == q) must not report rotation invalidation.
        MovingWorldFrame antipodal = new MovingWorldFrame("vs:ship/42", "minecraft:overworld", 10.0, 20.0, -5.0,
                0.0, -s, 0.0, -s, 2L);
        check(Math.abs(rotated.rotationCosine(antipodal) - 1.0) < 1e-12,
                "antipodal unit quaternions report rotation cosine 1.0");

        // Unnormalized quaternion inputs normalize cleanly; degenerate/non-finite inputs fail closed.
        MovingWorldFrame unnormalized = new MovingWorldFrame("sable:sub/1", "minecraft:overworld", 0.0, 0.0, 0.0,
                0.0, 0.0, 0.0, 5.0, 1L);
        checkClose(unnormalized.localToWorld(3.0, 4.0, 5.0), 3.0, 4.0, 5.0, "quaternion normalization preserves identity");
        expectInvalid(() -> new MovingWorldFrame("vs:bad", "minecraft:overworld", 0, 0, 0, 0, 0, 0, 0, 1),
                "zero-norm quaternion rejected");
        expectInvalid(() -> new MovingWorldFrame("vs:bad", "minecraft:overworld", Double.NaN, 0, 0, 0, 0, 0, 1, 1),
                "non-finite translation rejected");
        expectInvalid(() -> new MovingWorldFrame(" ", "minecraft:overworld", 0, 0, 0, 0, 0, 0, 1, 1),
                "blank moving-world id rejected");

        MovingWorldTracker tracker = new MovingWorldTracker();
        var reg = tracker.update(rotated);
        check(reg.geometryDirty() && reg.historyInvalidated() && reg.reason() == MovingWorldTracker.Reason.REGISTERED,
                "registering a moving world invalidates geometry and history");
        var antipodalUpdate = tracker.update(antipodal);
        check(!antipodalUpdate.geometryDirty() && !antipodalUpdate.historyInvalidated()
                        && antipodalUpdate.reason() == MovingWorldTracker.Reason.NONE,
                "antipodal quaternion update suppresses false invalidation");
        var jitter = tracker.update(new MovingWorldFrame("vs:ship/42", "minecraft:overworld",
                10.0002, 20.0, -5.0, 0.0, s, 0.0, s, 3L));
        check(jitter.reason() == MovingWorldTracker.Reason.NONE,
                "sub-epsilon translation jitter preserves geometry and history");
        var translated = tracker.update(new MovingWorldFrame("vs:ship/42", "minecraft:overworld",
                10.25, 20.0, -5.0, 0.0, s, 0.0, s, 4L));
        check(translated.geometryDirty() && translated.historyInvalidated()
                        && translated.reason() == MovingWorldTracker.Reason.TRANSLATED,
                "translation beyond epsilon invalidates geometry and history");
        var smallRot = tracker.update(new MovingWorldFrame("vs:ship/42", "minecraft:overworld",
                10.25, 20.0, -5.0, 0.0, Math.sin(Math.toRadians(92.0) * 0.5), 0.0, Math.cos(Math.toRadians(92.0) * 0.5), 5L));
        check(smallRot.geometryDirty() && smallRot.historyInvalidated()
                        && smallRot.reason() == MovingWorldTracker.Reason.ROTATED,
                "rotation beyond threshold invalidates geometry and history");

        // Local light transforms preserve emitter properties and never collide with handheld slots (-1..-4).
        SceneState.LightRec localLamp = new SceneState.LightRec(12345L, 1.0f, 2.0f, 0.0f, 0.8f, 0.2f, 0.8f, 1.0f, 180.0f, false, true);
        List<SceneState.LightRec> transformedA = tracker.transformLights("vs:ship/42", List.of(localLamp));
        List<SceneState.LightRec> transformedB = tracker.transformLights("vs:ship/42", List.of(localLamp));
        check(transformedA.size() == 1 && transformedA.get(0).key() == transformedB.get(0).key()
                        && (transformedA.get(0).key() < -4L || transformedA.get(0).key() > -1L)
                        && Math.abs(transformedA.get(0).intensity() - 180.0f) < 1e-5f
                        && transformedA.get(0).traced()
                        && !transformedA.get(0).handheld(),
                "transformed moving-world lights stay deterministic and preserve emitter properties");
        check(MovingWorldTracker.scopedKey(0L, 0L) != -1L, "scoped key helper never returns reserved handheld key -1");
        tracker.update(rotated);
        List<SceneState.LightRec> worldLights = tracker.transformLights("vs:ship/42", List.of(localLamp));
        SceneState scene = new SceneState();
        scene.assign(worldLights);
        int slot = scene.slotOfKey(worldLights.get(0).key());
        check(slot >= SceneState.HANDHELD_SLOTS, "transformed moving-world light uses a non-handheld scene slot");
        int epochBefore = scene.lightEpoch;
        scene.assign(tracker.transformLights("vs:ship/42", List.of(localLamp)));
        check(scene.lightEpoch == epochBefore && scene.slotOfKey(worldLights.get(0).key()) == slot,
                "stable transformed lights preserve slot assignment and reservoir epoch");

        var dimSameActive = tracker.onDimensionChange("minecraft:overworld");
        check(dimSameActive.reason() == MovingWorldTracker.Reason.NONE && tracker.size() == 1,
                "repeated same-dimension report keeps tracked sub-levels intact");
        var dimSwitch = tracker.onDimensionChange("minecraft:the_nether");
        check(dimSwitch.geometryDirty() && dimSwitch.historyInvalidated()
                        && dimSwitch.reason() == MovingWorldTracker.Reason.DIMENSION_CHANGED
                        && tracker.size() == 0,
                "dimension change clears tracked sub-levels and invalidates history");
        var dimSameEmpty = tracker.onDimensionChange("minecraft:the_nether");
        check(dimSameEmpty.reason() == MovingWorldTracker.Reason.NONE,
                "empty repeated dimension change produces no spurious invalidation");

        tracker.update(MovingWorldFrame.identity("sable:sub/9", "minecraft:the_nether", 1L));
        var unload = tracker.remove("sable:sub/9");
        check(unload.geometryDirty() && unload.historyInvalidated()
                        && unload.reason() == MovingWorldTracker.Reason.UNLOADED
                        && tracker.size() == 0,
                "unloading a sub-level removes it and invalidates history");
        check(tracker.remove("sable:sub/9").reason() == MovingWorldTracker.Reason.NONE,
                "removing an absent sub-level is a no-op");
        check(tracker.transformLights("sable:sub/9", List.of(localLamp)).isEmpty(),
                "absent or unloaded sub-levels emit no transformed lights");

        // Implicit dimension change via update clears stale frames from previous dimension.
        tracker.update(MovingWorldFrame.identity("vs:nether-ship", "minecraft:the_nether", 1L));
        var implicitDim = tracker.update(MovingWorldFrame.identity("vs:end-ship", "minecraft:the_end", 1L));
        check(implicitDim.reason() == MovingWorldTracker.Reason.DIMENSION_CHANGED
                        && tracker.get("vs:nether-ship") == null
                        && tracker.get("vs:end-ship") != null,
                "implicit dimension switch drops stale frames from the prior dimension");

        SrEngine engine = new SrEngine();
        SceneState engineScene = engine.scene;
        SceneState.LightRec engineLamp = new SceneState.LightRec(77L, 1.0f, 2.0f, 0.0f, 0.8f, 0.2f, 0.8f, 1.0f, 150.0f, false, true);
        MovingWorldFrame engineFrame = new MovingWorldFrame("vs:engine-ship", "minecraft:overworld", 10.0, 20.0, -5.0,
                0.0, s, 0.0, s, 10L);
        int engineEpoch = engineScene.lightEpoch;
        var engineReg = engine.updateMovingWorld(engineFrame, List.of(engineLamp));
        List<SceneState.LightRec> engineLights = engine.movingWorldLightSnapshot();
        check(engineReg.reason() == MovingWorldTracker.Reason.REGISTERED
                        && engineReg.historyInvalidated() && engine.movingWorldCount() == 1
                        && engineScene.lightEpoch != engineEpoch && engineLights.size() == 1
                        && Math.abs(engineLights.get(0).x() - 10.0f) < 1e-4f
                        && Math.abs(engineLights.get(0).y() - 22.0f) < 1e-4f
                        && Math.abs(engineLights.get(0).z() + 6.0f) < 1e-4f,
                "engine registers moving-world lights in world space and advances the light epoch");
        long engineKey = engineLights.get(0).key();
        int stableEpoch = engineScene.lightEpoch;
        var engineStable = engine.updateMovingWorld(engineFrame, List.of(engineLamp));
        check(engineStable.reason() == MovingWorldTracker.Reason.NONE
                        && engineScene.lightEpoch == stableEpoch,
                "stable moving-world engine updates preserve the light epoch");
        MovingWorldFrame engineMoved = new MovingWorldFrame("vs:engine-ship", "minecraft:overworld", 10.25, 20.0, -5.0,
                0.0, s, 0.0, s, 11L);
        int beforeMoveEpoch = engineScene.lightEpoch;
        var engineMovedResult = engine.updateMovingWorld(engineMoved, List.of(engineLamp));
        engineLights = engine.movingWorldLightSnapshot();
        check(engineMovedResult.reason() == MovingWorldTracker.Reason.TRANSLATED
                        && engineMovedResult.historyInvalidated()
                        && engineScene.lightEpoch != beforeMoveEpoch
                        && engineLights.size() == 1 && engineLights.get(0).key() == engineKey
                        && Math.abs(engineLights.get(0).x() - 10.25f) < 1e-4f,
                "moved moving-world frames update positions and invalidate light history");
        SceneState.LightRec engineLampMoved = new SceneState.LightRec(77L, 2.0f, 2.0f, 0.0f, 0.8f, 0.2f, 0.8f, 1.0f, 150.0f, false, true);
        int beforeLocalShiftEpoch = engineScene.lightEpoch;
        var engineLocalShift = engine.updateMovingWorld(engineMoved, List.of(engineLampMoved));
        engineLights = engine.movingWorldLightSnapshot();
        check(engineLocalShift.reason() == MovingWorldTracker.Reason.NONE
                        && engineScene.lightEpoch != beforeLocalShiftEpoch
                        && engineLights.size() == 1 && engineLights.get(0).key() == engineKey
                        && Math.abs(engineLights.get(0).z() + 7.0f) < 1e-4f,
                "local emitter movement with an unchanged frame invalidates light history");
        int keepEpoch = engineScene.lightEpoch;
        var engineKeep = engine.updateMovingWorld(engineMoved, null);
        check(engineKeep.reason() == MovingWorldTracker.Reason.NONE
                        && engineScene.lightEpoch == keepEpoch
                        && engine.movingWorldLightSnapshot().equals(engineLights),
                "null local lights keep previously registered moving-world emitters");
        int beforeRemoveEpoch = engineScene.lightEpoch;
        var engineRemove = engine.removeMovingWorld("vs:engine-ship");
        check(engineRemove.reason() == MovingWorldTracker.Reason.UNLOADED
                        && engineRemove.historyInvalidated()
                        && engine.movingWorldCount() == 0 && engine.movingWorldLightSnapshot().isEmpty()
                        && engineScene.lightEpoch != beforeRemoveEpoch,
                "engine moving-world removal drops lights and invalidates history");
        engine.updateMovingWorld(engineFrame, List.of(engineLamp));
        int beforeDimEpoch = engineScene.lightEpoch;
        var engineDim = engine.onMovingWorldDimensionChange("minecraft:the_nether");
        check(engineDim.reason() == MovingWorldTracker.Reason.DIMENSION_CHANGED
                        && engineDim.historyInvalidated()
                        && engine.movingWorldCount() == 0 && engine.movingWorldLightSnapshot().isEmpty()
                        && engineScene.lightEpoch != beforeDimEpoch,
                "engine moving-world dimension change clears lights and invalidates history");
        engine.updateMovingWorld(new MovingWorldFrame("sable:ship", "minecraft:the_nether", 3.0, 4.0, 5.0,
                0.0, 0.0, 0.0, 1.0, 12L), List.of(engineLamp));
        engine.onWorldChanged();
        check(engine.movingWorldCount() == 0 && engine.movingWorldLightSnapshot().isEmpty(),
                "engine world change clears tracked moving worlds and lights");
        engine.updateMovingWorld(engineFrame, List.of(engineLamp));
        int beforeClearEpoch = engineScene.lightEpoch;
        var engineClear = engine.clearMovingWorlds();
        check(engineClear.reason() == MovingWorldTracker.Reason.CLEARED
                        && engineClear.historyInvalidated()
                        && engine.movingWorldCount() == 0 && engine.movingWorldLightSnapshot().isEmpty()
                        && engineScene.lightEpoch != beforeClearEpoch,
                "clearing moving worlds drops lights and invalidates history");
    }

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError("FAIL: " + label);
        System.out.println("ok:   " + label);
    }

    private static void checkClose(double[] actual, double ex, double ey, double ez, String label) {
        check(Math.abs(actual[0] - ex) < 1e-9 && Math.abs(actual[1] - ey) < 1e-9 && Math.abs(actual[2] - ez) < 1e-9,
                label);
    }

    private static void expectInvalid(Runnable action, String label) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            System.out.println("ok:   " + label);
            return;
        }
        throw new AssertionError("FAIL: " + label);
    }
}
