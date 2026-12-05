package com.stickerpocket.app;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Random;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.w3c.dom.Node;

public final class GifWriterTest {
    public static void main(String[] args) throws Exception {
        int w = 457, h = 319;
        int[] colors = {0, 0xff0078f0, 0xff40e850, 0xffef2020, 0xffe8e8e8, 0xff242020};
        int[] pixels = new int[w * h];
        Random rng = new Random(707);
        for (int i = 0; i < pixels.length; i++) pixels[i] = colors[rng.nextInt(colors.length)];
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        GifWriter writer = new GifWriter(buffer, w, h, 0);
        writer.frame(pixels, 13); // Enough random indices to grow and reset the LZW dictionary.
        int[] gradient = new int[pixels.length];
        for (int i = 0; i < gradient.length; i++) gradient[i] = rng.nextInt() | 0xff000000;
        writer.frame(gradient, 27);
        int[] empty = new int[pixels.length];
        writer.frame(empty, 9);
        writer.finish();
        ImageReader reader = ImageIO.getImageReadersByFormatName("gif").next();
        try (ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(buffer.toByteArray()))) {
            reader.setInput(stream);
            if (reader.getNumImages(true) != 3) throw new AssertionError("frame count");
            for (int i = 0; i < 3; i++) {
                BufferedImage image = reader.read(i);
                int[] decoded = image.getRGB(0, 0, w, h, null, 0, w);
                if (i == 0 && !Arrays.equals(decoded, pixels)) throw new AssertionError("lossless palette / LZW");
                if (i == 2 && !Arrays.equals(decoded, empty)) throw new AssertionError("transparency");
                if (i == 1) {
                    long error = 0;
                    for (int j = 0; j < gradient.length; j++) for (int shift = 0; shift <= 16; shift += 8)
                        error += Math.abs(((decoded[j] >> shift) & 255) - ((gradient[j] >> shift) & 255));
                    if (error > 16L * 3 * gradient.length) throw new AssertionError("palette quantization");
                }
                Node meta = reader.getImageMetadata(i).getAsTree("javax_imageio_gif_image_1.0");
                Node control = meta.getFirstChild();
                while (!"GraphicControlExtension".equals(control.getNodeName())) control = control.getNextSibling();
                int delay = Integer.parseInt(control.getAttributes().getNamedItem("delayTime").getNodeValue());
                if (delay != new int[]{13,27,9}[i]) throw new AssertionError("frame timing");
            }
        } finally { reader.dispose(); }
        System.out.println("GIF encoder pixels, palette, transparency, LZW resets and timing passed");
    }
}
