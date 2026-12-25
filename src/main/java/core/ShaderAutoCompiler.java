package core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compiles GLSL shaders (shaders_src/*) to SPIR-V (src/main/resources/shaders/*)
 * before the application runs. Uses glslc from the Vulkan SDK if available.
 *
 * <p>Shared GLSL lives in shaders_src/include and is pulled in with
 * {@code #extension GL_GOOGLE_include_directive : require} plus {@code -I}.
 * glslc prints source file and line for errors, and each output records its
 * include dependencies so editing an include recompiles every shader that uses it.</p>
 */
public class ShaderAutoCompiler {
    private static final String INCLUDE_DIR = "shaders_src/include";
    private static final Pattern INCLUDE = Pattern.compile("^\\s*#\\s*include\\s*[<\"]([^>\"]+)[>\"]");
    private static final String RECOMPILE_PROPERTY = "onestep.shaders.recompile";

    private static String findGlslc() {
        // Check VULKAN_SDK
        String sdk = System.getenv("VULKAN_SDK");
        if (sdk != null) {
            String p = sdk + File.separator + "Bin" + File.separator + "glslc.exe";
            if (new File(p).exists()) return p;
            p = sdk + File.separator + "bin" + File.separator + "glslc";
            if (new File(p).exists()) return p;
        }
        // PATH
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String dir : pathEnv.split(File.pathSeparator)) {
                for (String name : new String[]{"glslc.exe", "glslc"}) {
                    File f = new File(dir, name);
                    if (f.exists()) return f.getAbsolutePath();
                }
            }
        }
        return null;
    }

    /** Known shader pairs. New shaders must be added here and loaded by name. */
    private static final String[][] SHADERS = {
            {"shader.vert", "vert.spv"},
            {"shader.frag", "frag.spv"},
            {"billboard.vert", "billboard_vert.spv"},
            {"brdf_lut.frag", "brdf_lut.spv"},
            {"irradiance.frag", "irradiance.spv"},
            {"prefilter.frag", "prefilter.spv"},
            {"composite.vert", "composite_vert.spv"},
            {"composite.frag", "composite_frag.spv"},
            {"debug_quad.vert", "debug_quad_vert.spv"},
            {"debug_quad.frag", "debug_quad_frag.spv"},
            {"bloom_bright.frag", "bloom_bright.spv"},
            {"bloom_down.frag", "bloom_down.spv"},
            {"bloom_up.frag", "bloom_up.spv"},
            {"gui.vert", "gui_vert.spv"},
            {"gui.frag", "gui_frag.spv"},
            {"ui_image.frag", "ui_image_frag.spv"},
            {"canvas.vert", "canvas_vert.spv"},
            {"canvas_solid.frag", "canvas_solid_frag.spv"},
            {"canvas_textured.frag", "canvas_textured_frag.spv"},
            {"canvas_shape.frag", "canvas_shape_frag.spv"},
            {"canvas_sdf.frag", "canvas_sdf_frag.spv"},
            {"sprite.vert", "sprite_vert.spv"},
            {"sprite.frag", "sprite_frag.spv"},
            {"sprite_sdf.frag", "sprite_sdf_frag.spv"},
            {"chunk.vert", "chunk_vert.spv"},
            {"chunk.frag", "chunk_frag.spv"},
            {"gizmo.vert", "gizmo_vert.spv"},
            {"gizmo.frag", "gizmo_frag.spv"},
            {"shadow.vert", "shadow_vert.spv"},
            {"shadow.frag", "shadow_frag.spv"},
            {"volumetric.frag", "volumetric_frag.spv"},
            {"water.vert", "water_vert.spv"},
            {"water.frag", "water_frag.spv"},
            {"equirect_to_cube.vert", "equirect_to_cube_vert.spv"},
            {"equirect_to_cube.frag", "equirect_to_cube_frag.spv"},
            {"depth_to_gbuffer.comp", "depth_to_gbuffer_comp.spv"},
            {"ssao.comp", "ssao_comp.spv"},
            {"ssao_blur.comp", "ssao_blur_comp.spv"},
            {"velocity.vert", "velocity_vert.spv"},
            {"velocity.frag", "velocity_frag.spv"},
            {"neighbourhood_reconstruct.comp", "neighbourhood_reconstruct_comp.spv"},
            {"velocity_tile.comp", "velocity_tile_comp.spv"},
            {"velocity_dilate.comp", "velocity_dilate_comp.spv"},
            {"taa.vert", "taa_vert.spv"},
            {"taa.frag", "taa_frag.spv"},
            // M3x + Step 0.5
            {"draw3d.vert", "draw3d_vert.spv"},
            {"draw3d.frag", "draw3d_frag.spv"},
            {"draw3d_glass.frag", "draw3d_glass_frag.spv"},
            {"draw3d_shadow.vert", "draw3d_shadow_vert.spv"},
            {"line.vert", "line_vert.spv"},
            {"line.frag", "line_frag.spv"},
            {"chunk_shadow.vert", "chunk_shadow_vert.spv"}
    };

    public static void compileAll() {
        String glslc = findGlslc();
        if (glslc == null) {
            System.out.println("[ShaderAutoCompiler] glslc not found; skipping shader compile.");
            return;
        }
        File srcDir = new File("shaders_src");
        File outDir = new File("src/main/resources/shaders");
        if (!srcDir.exists()) return;
        outDir.mkdirs();
        Path depsDir = Path.of("build", "generated", "shader-deps");
        boolean force = Boolean.getBoolean(RECOMPILE_PROPERTY);

        for (String[] pair : SHADERS) {
            File src = new File(srcDir, pair[0]);
            if (!src.exists()) continue;
            File out = new File(outDir, pair[1]);
            try {
                LinkedHashSet<Path> deps = new LinkedHashSet<>();
                collectIncludes(src.toPath().toAbsolutePath().normalize(), deps);
                if (!force && isUpToDate(out, deps, depsDir.resolve(pair[1] + ".deps"))) {
                    continue;
                }
                List<String> cmd = new ArrayList<>();
                cmd.add(glslc);
                cmd.add("--target-env=vulkan1.0");
                cmd.add("-I");
                cmd.add(new File(INCLUDE_DIR).getAbsolutePath());
                cmd.add(src.getAbsolutePath());
                cmd.add("-o");
                cmd.add(out.getAbsolutePath());
                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.inheritIO(); // glslc diagnostics include file and line
                Process p = pb.start();
                int code = p.waitFor();
                if (code != 0) {
                    System.err.println("[ShaderAutoCompiler] Failed to compile " + src + " (exit " + code + ")");
                } else {
                    writeDeps(depsDir.resolve(pair[1] + ".deps"), deps);
                    System.out.println("[ShaderAutoCompiler] Compiled " + src + " -> " + out);
                }
            } catch (Exception e) {
                System.err.println("[ShaderAutoCompiler] Error compiling " + src + ": " + e.getMessage());
            }
        }
    }

    /** Recursively scans #include lines; relative paths resolve next to the source, then in include/. */
    static void collectIncludes(Path source, Set<Path> deps) throws IOException {
        source = source.toAbsolutePath().normalize();
        if (!deps.add(source)) return;
        if (!Files.isRegularFile(source)) return;
        for (String line : Files.readAllLines(source, StandardCharsets.UTF_8)) {
            Matcher m = INCLUDE.matcher(line);
            if (!m.find()) continue;
            String name = m.group(1).replace('\\', '/');
            Path resolved = source.getParent().resolve(name).normalize();
            if (!Files.isRegularFile(resolved)) {
                resolved = Path.of(INCLUDE_DIR, name).toAbsolutePath().normalize();
            }
            if (Files.isRegularFile(resolved)) collectIncludes(resolved, deps);
        }
    }

    private static boolean isUpToDate(File out, Set<Path> deps, Path manifest) throws IOException {
        if (!out.exists()) return false;
        long outputTime = out.lastModified();
        List<String> expected = new ArrayList<>();
        for (Path dep : deps) {
            if (!Files.isRegularFile(dep) || Files.getLastModifiedTime(dep).toMillis() > outputTime) return false;
            expected.add(dep.toAbsolutePath().normalize() + "|" + Files.getLastModifiedTime(dep).toMillis());
        }
        if (!Files.isRegularFile(manifest)) return false;
        try {
            return Files.readAllLines(manifest, StandardCharsets.UTF_8).equals(expected);
        } catch (IOException e) {
            return false;
        }
    }

    private static void writeDeps(Path manifest, Set<Path> deps) throws IOException {
        Files.createDirectories(manifest.getParent());
        List<String> lines = new ArrayList<>();
        for (Path dep : deps) {
            lines.add(dep.toAbsolutePath().normalize() + "|" + Files.getLastModifiedTime(dep).toMillis());
        }
        Files.write(manifest, lines, StandardCharsets.UTF_8);
    }

    public static void main(String[] args) {
        compileAll();
    }
}
