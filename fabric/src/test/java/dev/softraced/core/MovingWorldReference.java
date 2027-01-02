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
        check(Math.abs(tracker.get("vs:ship/42").tx - 10.0) < 1e-12,
                "sub-epsilon jitter retains the last accepted frame");
        MovingWorldTracker accumulator = new MovingWorldTracker();
        accumulator.update(MovingWorldFrame.identity("sable:jitter-ship", "minecraft:overworld", 1L));
        boolean accumulatedRotation = false;
        for (int i = 1; i <= 2; i++) {
            double half = Math.toRadians(0.6 * i) * 0.5;
            var result = accumulator.update(new MovingWorldFrame("sable:jitter-ship", "minecraft:overworld",
                    0, 0, 0, 0, Math.sin(half), 0, Math.cos(half), 1L + i));
            if (result.reason() == MovingWorldTracker.Reason.ROTATED) accumulatedRotation = true;
        }
        check(accumulatedRotation, "repeated sub-epsilon rotations accumulate against the stable reference");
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
        MovingWorldTracker precisionTracker = new MovingWorldTracker();
        precisionTracker.update(MovingWorldFrame.identity("sable:precision-ship", "minecraft:overworld", 1L));
        SceneState.LightRec precisionLamp = new SceneState.LightRec(88L, 1.25, 2.0, 0.0,
                0.8f, 0.2f, 0.8f, 1.0f, 180.0f, false, true);
        precisionTracker.update(new MovingWorldFrame("sable:precision-ship", "minecraft:overworld",
                20_000_000.125, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 2L));
        SceneState precisionScene = new SceneState();
        precisionScene.originX = 20_000_000;
        precisionScene.eyeX = 20_000_000.375;
        precisionScene.assign(precisionTracker.transformLights("sable:precision-ship", List.of(precisionLamp)));
        int precisionSlot = precisionScene.slotOfKey(
                precisionTracker.transformLights("sable:precision-ship", List.of(precisionLamp)).get(0).key());
        java.nio.ByteBuffer precisionPacked = GpuPacker.scene(precisionScene);
        check(precisionSlot >= SceneState.HANDHELD_SLOTS
                        && Math.abs(precisionPacked.getFloat(32) - 0.375f) < 1e-6f
                        && Math.abs(precisionPacked.getFloat(48 + precisionSlot * 48) - 1.375f) < 1e-6f,
                "camera-relative packing preserves block-scale precision at 20 million blocks");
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
        int beforeJitterEpoch = engineScene.lightEpoch;
        var engineJitter = engine.updateMovingWorld(new MovingWorldFrame("vs:engine-ship", "minecraft:overworld",
                10.2502, 20.0, -5.0, 0.0, s, 0.0, s, 12L), List.of(engineLamp));
        engineLights = engine.movingWorldLightSnapshot();
        check(engineJitter.reason() == MovingWorldTracker.Reason.NONE
                        && engineScene.lightEpoch == beforeJitterEpoch
                        && Math.abs(engineLights.get(0).x() - 10.25f) < 1e-4f,
                "sub-epsilon engine jitter keeps the stable light pose and epoch");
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
        engine.updateMovingWorld(new MovingWorldFrame("sable:same-id", "minecraft:overworld", 1.0, 2.0, 3.0,
                0.0, 0.0, 0.0, 1.0, 1L), List.of(engineLamp));
        var engineImplicitDim = engine.updateMovingWorld(new MovingWorldFrame("sable:same-id", "minecraft:the_end", 4.0, 5.0, 6.0,
                0.0, 0.0, 0.0, 1.0, 2L), null);
        check(engineImplicitDim.reason() == MovingWorldTracker.Reason.DIMENSION_CHANGED
                        && engine.movingWorldCount() == 1 && engine.movingWorldLightSnapshot().isEmpty(),
                "implicit dimension switch drops stale local emitters even when an id is reused");

        WorldView emptyWorld = new WorldView() {
            private final BlockData air = BlockData.airBlock();
            public int minY() { return 0; }
            public int maxYExclusive() { return 128; }
            public Object stateAt(int x, int y, int z) { return air; }
            public BlockData describe(Object state) { return air; }
            public boolean isAirSection(int x, int y, int z) { return true; }
        };
        SrEngine selectedEngine = new SrEngine();
        selectedEngine.config.perfMode = SrConfig.PERF_OFF;
        selectedEngine.config.scanColumnsPerTick = 1;
        SceneState.LightRec selectedLamp = new SceneState.LightRec(55L, 5.0f, 1.0f, 2.0f, 0.8f, 0.2f, 0.8f, 1.0f, 150.0f, false, true);
        MovingWorldFrame selectedFrame = MovingWorldFrame.identity("sable:selected-ship", "minecraft:overworld", 1L);
        selectedEngine.updateMovingWorld(selectedFrame, List.of(selectedLamp));
        PlayerView selectedPlayer = new PlayerView(0.5, 8.0, 0.5, 0.0, 0.0, 1.0, null, null);
        selectedEngine.tick(emptyWorld, selectedPlayer);
        long selectedKey = selectedEngine.movingWorldLightSnapshot().get(0).key();
        int selectedSlot = selectedEngine.scene.slotOfKey(selectedKey);
        check(selectedSlot >= SceneState.HANDHELD_SLOTS
                        && Math.abs(selectedEngine.scene.slots[selectedSlot].x() - 5.0f) < 1e-4f,
                "engine tick selects transformed moving-world lights into a scene slot");
        int selectedEpoch = selectedEngine.scene.lightEpoch;
        var selectedJitter = selectedEngine.updateMovingWorld(new MovingWorldFrame("sable:selected-ship", "minecraft:overworld",
                0.0002, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 2L), List.of(selectedLamp));
        check(selectedJitter.reason() == MovingWorldTracker.Reason.NONE
                        && selectedEngine.scene.lightEpoch == selectedEpoch
                        && Math.abs(selectedEngine.movingWorldLightSnapshot().get(0).x() - 5.0f) < 1e-4f,
                "engine tick selection suppresses sub-epsilon moving-world jitter");
        selectedEngine.updateMovingWorld(new MovingWorldFrame("sable:selected-ship", "minecraft:overworld",
                20.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 3L), List.of(selectedLamp));
        check(selectedEngine.scene.lightEpoch != selectedEpoch, "moving a selected moving-world light advances the light epoch");
        selectedEngine.tick(emptyWorld, selectedPlayer);
        selectedSlot = selectedEngine.scene.slotOfKey(selectedKey);
        check(selectedSlot >= SceneState.HANDHELD_SLOTS
                        && Math.abs(selectedEngine.scene.slots[selectedSlot].x() - 25.0f) < 1e-4f,
                "moving-world light movement forces reselection on the next tick");
        check(engine.scene.giHistoryReset, "engine moving-world events request GI history reset");
        check(selectedEngine.scene.giHistoryReset, "selected moving-world movement requests GI history reset");
        var packedScene = GpuPacker.scene(engine.scene);
        check(!engine.scene.giHistoryReset && packedScene != null, "packing the scene consumes the pending GI history reset");

        // worldSpaceAABB with identity frame returns the local box unchanged.
        MovingWorldFrame identityFrame = MovingWorldFrame.identity("sable:aabb", "minecraft:overworld", 1L);
        double[] identityAABB = identityFrame.worldSpaceAABB(1.0, 2.0, 3.0, 4.0, 5.0, 6.0);
        check(identityAABB.length == 6
                        && Math.abs(identityAABB[0] - 1.0) < 1e-9 && Math.abs(identityAABB[1] - 2.0) < 1e-9
                        && Math.abs(identityAABB[2] - 3.0) < 1e-9
                        && Math.abs(identityAABB[3] - 4.0) < 1e-9 && Math.abs(identityAABB[4] - 5.0) < 1e-9
                        && Math.abs(identityAABB[5] - 6.0) < 1e-9,
                "identity worldSpaceAABB returns the local box unchanged");

        // worldSpaceAABB with a 90-degree Y rotation swaps local X/Z into world Z/X.
        double rotS = Math.sqrt(0.5);
        MovingWorldFrame rotatedFrame = new MovingWorldFrame("sable:rot", "minecraft:overworld",
                10.0, 20.0, -5.0, 0.0, rotS, 0.0, rotS, 2L);
        double[] rotatedAABB = rotatedFrame.worldSpaceAABB(1.0, 2.0, 3.0, 2.0, 4.0, 4.0);
        // localToWorld(x,y,z) = (z + 10, y + 20, -x - 5) for a 90-degree Y rotation.
        // Corner (1,2,3) -> (13, 22, -6); corner (2,4,4) -> (14, 24, -7).
        // Conservative AABB: minX=13, minY=22, minZ=-7, maxX=14, maxY=24, maxZ=-6.
        check(Math.abs(rotatedAABB[0] - 13.0) < 1e-6 && Math.abs(rotatedAABB[1] - 22.0) < 1e-6
                        && Math.abs(rotatedAABB[2] + 7.0) < 1e-6
                        && Math.abs(rotatedAABB[3] - 14.0) < 1e-6 && Math.abs(rotatedAABB[4] - 24.0) < 1e-6
                        && Math.abs(rotatedAABB[5] + 6.0) < 1e-6,
                "rotated worldSpaceAABB contains all transformed corners");

        // worldSpaceAABB must contain every local corner transformed to world space.
        double[][] cornerChecks = {
                {1.0, 2.0, 3.0}, {2.0, 2.0, 3.0}, {1.0, 4.0, 3.0}, {2.0, 4.0, 3.0},
                {1.0, 2.0, 4.0}, {2.0, 2.0, 4.0}, {1.0, 4.0, 4.0}, {2.0, 4.0, 4.0}
        };
        boolean allContained = true;
        for (double[] corner : cornerChecks) {
            double[] worldPos = rotatedFrame.localToWorld(corner[0], corner[1], corner[2]);
            if (worldPos[0] < rotatedAABB[0] - 1e-6 || worldPos[0] > rotatedAABB[3] + 1e-6
                    || worldPos[1] < rotatedAABB[1] - 1e-6 || worldPos[1] > rotatedAABB[4] + 1e-6
                    || worldPos[2] < rotatedAABB[2] - 1e-6 || worldPos[2] > rotatedAABB[5] + 1e-6) {
                allContained = false;
                break;
            }
        }
        check(allContained, "worldSpaceAABB contains all eight rotated corners");

        // Geometry capture: identity frame maps local box to world bricks directly.
        List<Long> identityBricks = MovingWorldGeometryCapture.worldBricksCovered(
                identityFrame, 0, 0, 0, 1.0, 2.0, 3.0, 10.0, 5.0, 11.0);
        // World blocks x=1..10 -> bricks 0 and 1; y=2..5 -> brick 0; z=3..11 -> bricks 0 and 1.
        // Expected bricks: (0,0,0), (1,0,0), (0,0,1), (1,0,1)
        check(identityBricks.size() == 4, "identity geometry capture returns 4 bricks (" + identityBricks.size() + ")");

        // Geometry capture with rotation: a 1x1x1 box at (1,2,3) rotated 90 deg Y around origin (10,20,-5).
        // localToWorld(1,2,3) = (10, 22, -4); the rotated box spans world x=10, y=22..24, z=-6..-4.
        // Bricks relative to origin (0,0,0): x=10/8=1, y=22/8=2..3, z=-6/8=-1..-1 (floor division).
        List<Long> rotatedBricks = MovingWorldGeometryCapture.worldBricksCovered(
                rotatedFrame, 0, 0, 0, 1.0, 2.0, 3.0, 2.0, 4.0, 4.0);
        int[] rotatedUnpacked = MovingWorldGeometryCapture.unpackBrick(rotatedBricks.get(0));
        check(rotatedBricks.size() == 2
                        && rotatedUnpacked[0] == 1 && rotatedUnpacked[1] == 2 && rotatedUnpacked[2] == -1,
                "rotated geometry capture returns exact signed brick coordinates");

        // packBrick/unpackBrick round-trip positive and negative coordinates.
        long packed = MovingWorldGeometryCapture.packBrick(0x12345, 0x6789, 0xABC);
        int[] unpacked = MovingWorldGeometryCapture.unpackBrick(packed);
        check(unpacked[0] == 0x12345 && unpacked[1] == 0x6789 && unpacked[2] == 0xABC,
                "unpackBrick round-trips packed brick coordinates");
        int[] negativeUnpacked = MovingWorldGeometryCapture.unpackBrick(
                MovingWorldGeometryCapture.packBrick(-1, -2, -3));
        check(negativeUnpacked[0] == -1 && negativeUnpacked[1] == -2 && negativeUnpacked[2] == -3,
                "packBrick/unpackBrick preserve negative brick coordinates");

        // brickToWorld converts brick index to world block coordinate.
        check(MovingWorldGeometryCapture.brickToWorld(1, 0) == 8
                        && MovingWorldGeometryCapture.brickToWorld(-1, 0) == -8
                        && MovingWorldGeometryCapture.brickToWorld(3, 100) == 124,
                "brickToWorld converts brick index to world block coordinate");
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
