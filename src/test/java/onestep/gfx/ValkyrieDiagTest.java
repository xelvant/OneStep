package onestep.gfx;

import onestep.assets.Texture;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

class ValkyrieDiagTest {
    @Test
    void printMapSizes() throws Exception {
        Path path = Path.of("Game", "src", "main", "resources", "models", "aston_martin_valkyrie.glb");
        if (!Files.isRegularFile(path)) {
            System.out.println("DIAG: missing " + path.toAbsolutePath());
            return;
        }
        Model model = Model.load(path.toString());
        System.out.println("DIAG meshes=" + model.meshes().size() + " materials=" + model.materials().size()
                + " bounds=" + model.bounds());
        Map<Texture, Boolean> seen = new IdentityHashMap<>();
        int shown = 0;
        for (int i = 0; i < model.materials().size() && shown < 14; i++) {
            Material m = model.material(i);
            Texture[] maps = {m.albedoTexture(), m.normalTexture(), m.roughnessTexture(),
                    m.metallicTexture(), m.aoTexture(), m.emissiveTexture()};
            String[] names = {"albedo", "normal", "rough", "metal", "ao", "emissive"};
            StringBuilder sb = new StringBuilder("DIAG mat[" + i + "] " + m.name() + " alpha=" + m.alphaMode()
                    + " rough=" + m.roughness() + " metal=" + m.metallic());
            boolean any = false;
            for (int k = 0; k < maps.length; k++) {
                Texture t = maps[k];
                if (t == null) continue;
                any = true;
                if (seen.put(t, Boolean.TRUE) == null) {
                    try {
                        t.streamReady().get(30, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        sb.append(" ").append(names[k]).append("=TIMEOUT");
                        continue;
                    }
                }
                sb.append(" ").append(names[k]).append("=").append(t.streamSourceWidth()).append('x')
                        .append(t.streamSourceHeight()).append(t.options().srgb ? "(s)" : "(l)");
            }
            if (any) { System.out.println(sb); shown++; }
        }
    }
}
