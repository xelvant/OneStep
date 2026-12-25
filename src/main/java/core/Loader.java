package core;

import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

public class Loader {
    public static class ImageData {
        public int width;
        public int height;
        public int channels;
        public ByteBuffer pixels; // RGBA or as loaded
    }

    public static ImageData loadImage(String path) {
        return loadImage(path, 4);
    }

    public static ImageData loadImage(String path, int desiredChannels) {
        return decode(readAllBytes(path), desiredChannels, path);
    }

    public static ImageData loadImage(byte[] fileBytes) { return loadImage(fileBytes, 4); }

    /** Decodes an already-loaded PNG/JPEG file; used by in-memory asset imports. */
    public static ImageData loadImage(byte[] fileBytes, int desiredChannels) {
        if (fileBytes == null || fileBytes.length == 0) throw new RuntimeException("Empty image bytes");
        ByteBuffer bytes = MemoryUtil.memAlloc(fileBytes.length);
        bytes.put(fileBytes).flip();
        return decode(bytes, desiredChannels, "memory");
    }

    private static ImageData decode(ByteBuffer fileBytes, int desiredChannels, String label) {
        ImageData img = new ImageData();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer w = stack.mallocInt(1);
            IntBuffer h = stack.mallocInt(1);
            IntBuffer c = stack.mallocInt(1);
            ByteBuffer pixels = STBImage.stbi_load_from_memory(fileBytes, w, h, c, desiredChannels);
            if (pixels == null) {
                throw new RuntimeException("Failed to load image: " + label + " -> " + STBImage.stbi_failure_reason());
            }
            img.width = w.get(0);
            img.height = h.get(0);
            img.channels = desiredChannels > 0 ? desiredChannels : c.get(0);
            img.pixels = pixels;
        } finally {
            MemoryUtil.memFree(fileBytes);
        }
        return img;
    }

    public static void freeImage(ImageData img) {
        if (img != null && img.pixels != null) {
            STBImage.stbi_image_free(img.pixels);
            img.pixels = null;
        }
    }

    private static ByteBuffer readAllBytes(String path) {
        // Try classpath resource first (built-in textures are small).
        InputStream is = Loader.class.getClassLoader().getResourceAsStream(path);
        if (is == null) {
            // Imported textures are files. Read straight into a direct buffer so a
            // large image is not copied into a heap ByteArrayOutputStream first.
            Path file = Path.of(path);
            if (!Files.isRegularFile(file)) {
                throw new RuntimeException("Image not found: " + path);
            }
            try (SeekableByteChannel channel = Files.newByteChannel(file, StandardOpenOption.READ)) {
                long size = channel.size();
                if (size > Integer.MAX_VALUE) {
                    throw new RuntimeException("Image too large: " + path);
                }
                ByteBuffer bb = MemoryUtil.memAlloc((int) size);
                while (bb.hasRemaining() && channel.read(bb) >= 0) {
                    // keep reading
                }
                bb.flip();
                return bb;
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
        try (InputStream in = is) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            byte[] bytes = bos.toByteArray();
            ByteBuffer bb = MemoryUtil.memAlloc(bytes.length);
            bb.put(bytes).flip();
            return bb;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }
}