package onestep.gfx2d;

import onestep.internal.gfx2d.CanvasQueue;
import onestep.internal.gfx2d.PathTessellator;
import onestep.internal.gfx2d.SpriteQueue;
import onestep.math.Color;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class M2CpuTests {
    @Test void pathFlattenAndBounds() {
        Path p = Path.create().moveTo(0, 0).lineTo(100, 0).lineTo(100, 100).close();
        p.flatten(0.5f);
        assertEquals(4, p.flattenedCount());
        assertEquals(0f, p.boundsMin().x, 1e-5f);
        assertEquals(100f, p.boundsMax().y, 1e-5f);
    }

    @Test void polygonTriangulationCoversQuad() {
        float[] quad = {0,0, 10,0, 10,10, 0,10};
        int[] indices = new PathTessellator().triangulate(quad, 4);
        assertEquals(6, indices.length);
        boolean sawFirst = false, sawLast = false;
        for (int i : indices) {
            sawFirst |= i == 0;
            sawLast |= i == 3;
        }
        assertTrue(sawFirst && sawLast);
    }

    @Test void canvasQueueIsReusable() {
        CanvasQueue q = new CanvasQueue();
        float[] xy = {0,0, 1,0, 0,1, 1,1};
        float[] uv = {0,0, 1,0, 0,1, 1,1};
        int[] colors = {1,2,3,4};
        float[] params = new float[4], geom = new float[4];
        q.add(3, BlendMode.ADD, 7, null, 0,0,1,1, xy, uv, colors, params, geom,
                0,0,0,0,0,false);
        q.add(4, BlendMode.ALPHA, -2, null, 0,0,1,1, xy, uv, colors, params, geom,
                0,0,0,0,0,false);
        assertEquals(2, q.size());
        assertEquals(7, q.layerAt(0));
        assertEquals(BlendMode.ADD.ordinal(), q.blendAt(0));
        assertEquals(4, q.colorAt(1, 3));
        q.clear();
        assertEquals(0, q.size());
        q.add(1, BlendMode.NONE, 0, null, 0,0,1,1, xy, uv, colors, params, geom,
                0,0,0,0,0,false);
        assertEquals(1, q.size());
        assertEquals(1, q.shaderAt(0));
    }

    @Test void spriteQueueStableLayerSort() {
        SpriteQueue q = new SpriteQueue();
        q.add(null,0,0,1,1, 0,0,0,1,1,0,1,1,.5f,.5f,0,0,0,1,0,
                2,0,BlendMode.ALPHA,0,0,0,0,false,false,false,false);
        q.add(null,0,0,1,1, 0,0,0,1,1,0,1,1,.5f,.5f,0,0,0,1,0,
                1,10,BlendMode.ALPHA,0,0,0,0,false,false,false,false);
        q.add(null,0,0,1,1, 0,0,0,1,1,0,1,1,.5f,.5f,0,0,0,1,0,
                1,20,BlendMode.ALPHA,0,0,0,0,false,false,false,false);
        int[] order = q.sorted();
        assertEquals(1, order[0]);
        assertEquals(2, order[1]);
        assertEquals(0, order[2]);
    }

    @Test void gradientSamplesWithoutAllocation() {
        Gradient g = Gradient.horizontal(Color.BLACK, Color.WHITE);
        Color out = new Color();
        g.sampleInto(0f, 0f, out);
        assertEquals(0f, out.r, 1e-5f);
        g.sampleInto(1f, 0f, out);
        assertEquals(1f, out.r, 1e-5f);
    }

    @Test void colorConversionPreservesAlpha() {
        Color srgb = new Color(0.5f, 0.25f, 0.75f, 0.4f);
        Color linear = srgb.toLinear();
        assertEquals((float)Math.pow(0.5, 2.2), linear.r, 1e-4f);
        assertEquals(0.4f, linear.a, 1e-6f);
        Color back = linear.toSrgb();
        assertEquals(srgb.r, back.r, 1e-3f);
    }
}
