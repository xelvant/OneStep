import core.Renderer;
import core.ShaderAutoCompiler;
import core.StructureGizmo;
import core.Window;
import onestep.assets.Assets;
import onestep.core.Log;
import onestep.world.BlockType;

import static org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE;
import static org.lwjgl.glfw.GLFW.glfwSetWindowShouldClose;

/**
 * M3b structure wireframe sample: spawn a 3D structure editor object like a light, drag its corner
 * boxes by one voxel, Shift-drag a box to move the whole region, right-click a box to save JSON +
 * compiled .struct or delete the region. Interior clicks select entities normally.
 */
public class Main {
    private static final String TEX = "tiles/bricks/diffuse.png";
    private static final BlockType WIRE = BlockType.create("wire_stone")
            .size(1f, 1f, 1f).texture(Assets.texture(TEX)).register();

    public static void main(String[] args) {
        Window window = new Window();
        window.init();
        ShaderAutoCompiler.compileAll();

        Renderer renderer = new Renderer();
        renderer.init(window);
        renderer.getCamera().position.set(0f, 2f, 8f);

        StructureGizmo demo = renderer.structureEditor().spawn(
                "demo_hut", 0f, 1f, -6f, 5f, 3f, 4f);
        Log.info("M3b_StructureEditor: ready fill=%s %s", WIRE.name, demo.status());
        Log.info("M3b_StructureEditor: drag corner box=resize 1 voxel  Shift+box=move  interior click=select entity  RMB box=save/delete");
        Log.info("M3b_StructureEditor: JSON source -> %s", demo.sourcePath());

        boolean autoQuit = Boolean.getBoolean("onestep.sample.autoquit");
        boolean forceSave = Boolean.getBoolean("onestep.sample.forceSave");
        boolean forceResize = Boolean.getBoolean("onestep.sample.forceResize");
        boolean forceDelete = Boolean.getBoolean("onestep.sample.forceDelete");
        int quitFrame = Integer.getInteger("onestep.sample.frames", 180);
        int frame = 0;

        try {
            while (!renderer.shouldClose()) {
                long before = System.nanoTime();
                window.pollEvents();
                renderer.update(1f / 60f);
                renderer.render();
                renderer.endFrame();
                frame++;

                if (window.isKeyPressed(GLFW_KEY_ESCAPE)) break;
                if (frame % 60 == 0) {
                    Log.info("M3b_StructureEditor stats frame=%d frame=%.2fms | %s",
                            frame, (System.nanoTime() - before) / 1_000_000f, demo.status());
                }
                if (forceSave && frame == 40) {
                    renderer.structureEditor().saveAsync(demo, null);
                    Log.info("M3b_StructureEditor: queued async save -> %s", demo.sourcePath());
                }
                if (forceSave && frame == 60) {
                    Log.info("M3b_StructureEditor: %s", renderer.structureEditor().status());
                }
                if (forceResize && frame == 60) {
                    demo.setRegionVoxel(demo.vx() + 1, demo.vy(), demo.vz(),
                            demo.sx() + 3, demo.sy() + 1, demo.sz() + 5);
                    Log.info("M3b_StructureEditor: forced voxel resize/move %s", demo.status());
                }
                if (forceDelete && frame == 80) {
                    renderer.structureEditor().select(demo);
                    renderer.structureEditor().deleteSelected();
                    Log.info("M3b_StructureEditor: %s", renderer.structureEditor().status());
                    demo = renderer.structureEditor().spawn("restored_hut", 0f, 1f, -6f, 4f, 3f, 4f);
                }
                if (autoQuit && frame > quitFrame) {
                    glfwSetWindowShouldClose(window.handle, true);
                }
            }
        } finally {
            renderer.cleanup();
            window.destroy();
        }
        Log.info("M3b_StructureEditor: exited cleanly after %d frames", frame);
    }
}
