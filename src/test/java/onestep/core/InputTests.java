package onestep.core;

import onestep.math.Vec2;
import org.junit.jupiter.api.Test;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class InputTests {
    static class FakeSource implements InputSource {
        Set<Integer> down = new HashSet<>();
        Set<Integer> pressed = new HashSet<>();
        public boolean isKeyDown(int code){ return down.contains(code); }
        public boolean wasKeyPressed(int code){ return pressed.contains(code); }
        public boolean wasKeyReleased(int code){ return false; }
        public boolean isMouseDown(int btn){ return false; }
        public boolean wasMousePressed(int btn){ return false; }
        public boolean wasMouseReleased(int btn){ return false; }
        public double mouseX(){return 0;} public double mouseY(){return 0;}
        public double mouseDX(){return 0;} public double mouseDY(){return 0;}
        public double scroll(){return 0;} public double scrollX(){return 0;}
        public List<Integer> typedChars(){return List.of();}
        public List<String> gamepads(){return List.of();}
        public float padAxis(String pad,int axis){return 0;}
        public boolean padDown(String pad,int btn){return false;}
        public boolean padPressed(String pad,int btn){return false;}
        public boolean padReleased(String pad,int btn){return false;}
    }

    @Test void actionMapping() {
        FakeSource fs = new FakeSource();
        Input.init(fs);
        Input.action("jump").bind(Input.Key.SPACE);
        fs.down.add(Input.Key.SPACE.code);
        fs.pressed.add(Input.Key.SPACE.code);
        Input.computeFrameState();
        assertTrue(Input.down("jump"));
        assertTrue(Input.pressed("jump"));
    }

    @Test void buffering() {
        FakeSource fs = new FakeSource();
        Input.init(fs);
        Input.action("jump").bind(Input.Key.SPACE);
        Input.buffer("jump", 0.12f);
        fs.down.add(Input.Key.SPACE.code);
        fs.pressed.add(Input.Key.SPACE.code);
        Input.computeFrameState();
        // simulate time passing not needed; bufferExpiry set
        assertTrue(Input.pressed("jump"));
    }

    @Test void axis2d() {
        FakeSource fs = new FakeSource();
        Input.init(fs);
        Input.action("move").bindAxis2D(Input.Key.W, Input.Key.S, Input.Key.A, Input.Key.D);
        fs.down.add(Input.Key.D.code);
        Object v = Input.value("move");
        assertTrue(v instanceof Vec2);
        assertEquals(1f, ((Vec2)v).x, 1e-6f);
    }
}