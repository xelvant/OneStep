package onestep.gfx2d;

import onestep.assets.Texture;
import onestep.internal.gfx2d.CanvasQueue;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CanvasImageFitTests {
    @Test void fitPreservesAspectAndCenters() {
        CanvasQueue queue = new CanvasQueue();
        Canvas canvas = new Canvas(queue);
        Texture texture = Texture.createDynamic(200, 100);

        canvas.drawImageFit(texture, 10f, 20f, 80f, 80f);

        assertEquals(1, queue.size());
        assertEquals(10f, queue.quadXAt(0, 0), 1e-5f);
        assertEquals(40f, queue.quadYAt(0, 0), 1e-5f);
        assertEquals(90f, queue.quadXAt(0, 1), 1e-5f);
        assertEquals(40f, queue.quadYAt(0, 1), 1e-5f);
        assertEquals(10f, queue.quadXAt(0, 2), 1e-5f);
        assertEquals(80f, queue.quadYAt(0, 2), 1e-5f);
        assertEquals(0f, queue.localU0At(0), 1e-5f);
        assertEquals(1f, queue.localV1At(0), 1e-5f);
    }

    @Test void coverCropsSourceAndFillsBox() {
        CanvasQueue queue = new CanvasQueue();
        Canvas canvas = new Canvas(queue);
        Texture texture = Texture.createDynamic(200, 100);

        canvas.drawImageCover(texture, 10f, 20f, 80f, 80f);

        assertEquals(1, queue.size());
        assertEquals(10f, queue.quadXAt(0, 0), 1e-5f);
        assertEquals(20f, queue.quadYAt(0, 0), 1e-5f);
        assertEquals(90f, queue.quadXAt(0, 3), 1e-5f);
        assertEquals(100f, queue.quadYAt(0, 3), 1e-5f);
        assertEquals(0.25f, queue.localU0At(0), 1e-5f);
        assertEquals(0.75f, queue.localU1At(0), 1e-5f);
        assertEquals(0f, queue.localV0At(0), 1e-5f);
        assertEquals(1f, queue.localV1At(0), 1e-5f);
    }

    @Test void stretchMatchesSizedDraw() {
        CanvasQueue fitQueue = new CanvasQueue();
        CanvasQueue stretchQueue = new CanvasQueue();
        Texture texture = Texture.createDynamic(200, 100);

        new Canvas(fitQueue).drawImage(texture, 4f, 5f, 60f, 30f);
        new Canvas(stretchQueue).drawImageStretch(texture, 4f, 5f, 60f, 30f);

        assertEquals(1, fitQueue.size());
        assertEquals(1, stretchQueue.size());
        for (int corner = 0; corner < 4; corner++) {
            assertEquals(fitQueue.quadXAt(0, corner), stretchQueue.quadXAt(0, corner), 1e-6f);
            assertEquals(fitQueue.quadYAt(0, corner), stretchQueue.quadYAt(0, corner), 1e-6f);
        }
    }
}
