package tel.eden.mod.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/** The declared-size check that runs before any image preview is decoded. */
class ImagePreviewSizeLimitTest {

	@Test
	void readsTheSizeOfAnOrdinaryPng() throws Exception {
		assertEquals(64L * 32, ImagePreviewManager.declaredPixels(png(64, 32)));
	}

	@Test
	void seesAHugeDeclaredPngWithoutDecodingIt() throws Exception {
		byte[] data = png(1, 1);
		// IHDR width/height sit at bytes 16-23; claim 50000x50000 in a 70-byte file.
		writeInt(data, 16, 50_000);
		writeInt(data, 20, 50_000);

		assertTrue(ImagePreviewManager.declaredPixels(data) > ImagePreviewManager.MAX_IMAGE_PIXELS);
	}

	@Test
	void seesAGifWhoseCanvasIsHugeEvenIfItsFrameIsTiny() {
		byte[] gif = {'G', 'I', 'F', '8', '9', 'a', (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, // 65535x65535 logical screen
				0, 0, 0, 0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0, // one 1x1 frame
				2, 2, 0x44, 1, 0, 0x3B,};

		assertTrue(ImagePreviewManager.declaredPixels(gif) > ImagePreviewManager.MAX_IMAGE_PIXELS);
	}

	@Test
	void unknownBytesHaveNoSize() {
		assertEquals(-1, ImagePreviewManager.declaredPixels(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}));
	}

	private static byte[] png(int width, int height) throws Exception {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), "png", out);
		return out.toByteArray();
	}

	private static void writeInt(byte[] data, int at, int value) {
		data[at] = (byte) (value >>> 24);
		data[at + 1] = (byte) (value >>> 16);
		data[at + 2] = (byte) (value >>> 8);
		data[at + 3] = (byte) value;
	}
}
