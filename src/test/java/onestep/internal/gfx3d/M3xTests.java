package onestep.internal.gfx3d;

import onestep.gfx.Debug;
import onestep.gfx.Draw3D;
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Vec3;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.*;

class M3xTests {
    @BeforeEach void clear() {
        Draw3DQueue.active().clear();
        DebugState.instance().showBounds = false;
        DebugState.instance().showNormals = false;
        DebugState.instance().showChunks = false;
        DebugState.instance().showLights = false;
    }

    @Test void queueStartsEmptyAndResetsState() {
        Draw3D.setLayer(7);
        Draw3D.setBlend(Draw3D.BLEND_ADD);
        Draw3D.setDepthTest(false);
        Draw3D.setCull(Draw3D.CULL_BACK);
        Draw3D.setUnlit(true);
        Draw3D.setLineWidth(0.25f);

        Draw3DQueue.FrameData f = Draw3DQueue.active();
        assertEquals(7, f.layer());
        assertEquals(Draw3DQueue.BLEND_ADD, f.blend());
        assertFalse(f.depthTest());
        assertEquals(Draw3DQueue.CULL_BACK, f.cull());
        assertTrue(f.unlit());
        assertEquals(0.25f, f.lineWidth());
        assertEquals((0) | (2 << 1) | (1 << 3) | 32, f.variant());

        Draw3D.resetState();
        assertEquals(0, f.layer());
        assertEquals(Draw3DQueue.BLEND_NONE, f.blend());
        assertTrue(f.depthTest());
        assertEquals(Draw3DQueue.CULL_NONE, f.cull());
        assertFalse(f.unlit());
        assertEquals(0.03f, f.lineWidth());
        assertEquals(1, f.variant());
    }

    @Test void solidPrimitivesAppendReusableVertexAndIndexData() {
        Draw3D.box(new Aabb(-1f, 0f, -1f, 1f, 2f, 1f), Color.WHITE);
        Draw3DQueue.FrameData f = Draw3DQueue.active();
        assertEquals(36, f.solidVertexCount);
        assertEquals(36, f.solidIndexCount);
        assertEquals(12, f.solidCommands);
        assertEquals(12, f.solidIndexCount / 3);

        Draw3D.sphere(new Vec3(), 2f, 8, Color.rgb(1f, 0f, 0f));
        assertEquals(45, f.solidVertexCount - 36);
        assertEquals(192, f.solidIndexCount - 36);
        assertEquals(64, (f.solidIndexCount - 36) / 3);
        for (int i = 0; i < f.solidIndexCount; i++) {
            assertTrue(f.solidIndices[i] >= 0 && f.solidIndices[i] < f.solidVertexCount);
        }
    }

    @Test void lineWidthAndRayNormalizationAreDeterministic() {
        Draw3D.setLineWidth(0.08f);
        Draw3D.line(new Vec3(), new Vec3(1f, 0f, 0f), Color.WHITE);
        Draw3D.ray(new Vec3(0f, 1f, 0f), new Vec3(0f, 0f, 5f), 2f, Color.WHITE);
        Draw3DQueue.FrameData f = Draw3DQueue.active();
        assertEquals(2, f.lineCount);
        int o = Draw3DQueue.LINE_FLOATS;
        assertEquals(0f, f.lines[o], 0f);
        assertEquals(1f, f.lines[o + 1], 0f);
        assertEquals(0f, f.lines[o + 2], 0f);
        assertEquals(0f, f.lines[o + 3], 0f);
        assertEquals(1f, f.lines[o + 4], 0f);
        assertEquals(2f, f.lines[o + 5], 0f);
        assertEquals(0.08f, f.lines[o + 10], 0f);
    }

    @Test void layersSortCommandsWithoutLosingPayloads() {
        Draw3D.setLayer(2);
        Draw3D.line(new Vec3(2f, 0f, 0f), new Vec3(3f, 0f, 0f), Color.RED, 0.11f);
        Draw3D.text("B", new Vec3(2f, 0f, 0f), Color.WHITE, 0.5f);
        Draw3D.setLayer(1);
        Draw3D.line(new Vec3(0f, 0f, 0f), new Vec3(1f, 0f, 0f), Color.GREEN, 0.07f);
        Draw3D.text("A", new Vec3(0f, 0f, 0f), Color.WHITE, 0.4f);

        Draw3DQueue.FrameData f = Draw3DQueue.active();
        assertEquals(1, f.lineLayer[0]);
        assertEquals(2, f.lineLayer[1]);
        assertEquals(0f, f.lines[0], 0f);
        assertEquals(2f, f.lines[Draw3DQueue.LINE_FLOATS], 0f);
        assertEquals(0.07f, f.lines[10], 0f);
        assertEquals(0.11f, f.lines[Draw3DQueue.LINE_FLOATS + 10], 0f);
        assertEquals(1, f.textLayer[0]);
        assertEquals(2, f.textLayer[1]);
        assertEquals("A", f.textValue[0]);
        assertEquals("B", f.textValue[1]);
        assertEquals(0.4f, f.text[3], 0f);
        assertEquals(0.5f, f.text[Draw3DQueue.TEXT_FLOATS + 3], 0f);
    }

    @Test void swapPublishesRenderSnapshotAndClearsNewActiveFrame() {
        Draw3D.line(new Vec3(), new Vec3(1f, 0f, 0f), Color.WHITE);
        Draw3DQueue.swap();
        assertEquals(1, Draw3DQueue.renderData().lineCount);
        assertEquals(0, Draw3DQueue.active().lineCount);
        Draw3D.line(new Vec3(), new Vec3(0f, 1f, 0f), Color.WHITE);
        assertEquals(1, Draw3DQueue.active().lineCount);
        assertEquals(1, Draw3DQueue.renderData().lineCount);
        Draw3DQueue.swap();
        Draw3DQueue.swap();
        assertEquals(0, Draw3DQueue.renderData().lineCount);
    }

    @Test void debugTogglesGateWorldHelpers() {
        Draw3DQueue.FrameData f = Draw3DQueue.active();
        Debug.bounds(new Aabb(), Color.WHITE);
        Debug.light(new Vec3(), Color.WHITE, 1f);
        Debug.normal(new Vec3(), new Vec3(0f, 1f, 0f), 1f);
        assertEquals(0, f.lineCount);

        Debug.showBounds(true);
        Debug.showLights(true);
        Debug.showNormals(true);
        Debug.bounds(new Aabb(), Color.WHITE);
        Debug.light(new Vec3(), Color.WHITE, 1f);
        Debug.normal(new Vec3(), new Vec3(0f, 1f, 0f), 1f);
        assertTrue(f.lineCount > 0);
    }

    @Test void debugTimersGraphsAndCommandsUseFixedStorage() {
        String category = "m3x-test-timer";
        String label = "m3x-test-graph";
        String command = "m3x-test-command";
        Debug.begin(category);
        for (int i = 0; i < 1000; i++) DebugState.instance().execute("unused");
        Debug.end(category);
        assertTrue(Debug.timing(category) >= 0f);

        Debug.graph(label, 2f);
        Debug.graph(label, 4f);
        assertEquals(4f, Debug.graphLast(label), 0f);
        assertEquals(3f, Debug.graphAverage(label), 0f);

        int[] calls = {0};
        Debug.command(command, args -> calls[0]++);
        assertTrue(Debug.execute(command));
        assertFalse(Debug.execute("m3x-unregistered-command"));
        assertEquals(1, calls[0]);
        assertTrue(Debug.stats().contains("draw3d:"));
        assertTrue(Debug.stats().contains(category));
    }

    @Test void vectorFontProvidesStableStrokeCounts() {
        assertEquals(18, VectorFont.pixels(VectorFont.glyph('A')));
        assertEquals(18, VectorFont.pixels(VectorFont.glyph('a')));
        assertEquals(19, VectorFont.pixels(VectorFont.glyph('0')));
        assertNull(VectorFont.glyph(' '));
        assertEquals(0, VectorFont.pixels(VectorFont.glyph(' ')));
    }

    @Test void publicFacadesExposeNoVulkanTypes() throws Exception {
        assertNoVulkanTypes(Draw3D.class);
        assertNoVulkanTypes(Debug.class);
    }

    private static void assertNoVulkanTypes(Class<?> type) {
        for (Method m : type.getDeclaredMethods()) {
            if (!java.lang.reflect.Modifier.isPublic(m.getModifiers())) continue;
            for (Class<?> p : m.getParameterTypes()) assertPublicType(p);
            assertPublicType(m.getReturnType());
        }
    }

    private static void assertPublicType(Class<?> type) {
        String name = type.getName();
        assertFalse(name.startsWith("org.lwjgl."), name);
        assertFalse(name.startsWith("vulkan."), name);
        assertFalse(name.startsWith("onestep.internal."), name);
    }
}
