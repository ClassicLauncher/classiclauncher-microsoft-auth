package net.classiclauncher.extension.microsoftauth;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.InputStream;

import javax.imageio.ImageIO;

import net.classiclauncher.launcher.ui.BackgroundRenderer;

/**
 * Tiles an image across the panel surface with optional darkness overlay and saturation boost.
 *
 * <p>
 * The tile image is loaded from this extension's own classloader via {@link Class#getResourceAsStream}, so the resource
 * must be bundled in the extension JAR.
 *
 * <p>
 * Configuration examples:
 * <ul>
 * <li>Alpha style (plain tile): {@code new TiledBackgroundRenderer("/assets/background.png", 2, 0f, 1.0f)}</li>
 * <li>V1.1 style (dark + saturated): {@code new TiledBackgroundRenderer("/assets/background.png", 2, 0.3f, 1.2f)}</li>
 * </ul>
 *
 * <p>
 * If the image resource fails to load, {@link #paint} is a no-op — the launcher's built-in {@code #1E1E1E} gray
 * fallback shows through from {@code BackgroundPanel}.
 */
public class TiledBackgroundRenderer implements BackgroundRenderer {

	private final BufferedImage scaledTile;
	private final float darknessAlpha;

	/**
	 * Creates a tiled background renderer.
	 *
	 * @param resourcePath
	 *            classpath resource path to the tile image (e.g. {@code "/assets/background.png"})
	 * @param scale
	 *            integer scale multiplier for pixel-art upscaling (must be ≥ 1)
	 * @param darknessAlpha
	 *            darkness overlay opacity: 0.0 = none, 1.0 = fully black
	 * @param saturationBoost
	 *            saturation multiplier: 1.0 = unchanged, values &gt; 1.0 boost saturation
	 */
	public TiledBackgroundRenderer(String resourcePath, int scale, float darknessAlpha, float saturationBoost) {
		this.darknessAlpha = darknessAlpha;
		this.scaledTile = loadAndScale(resourcePath, scale, saturationBoost);
	}

	private BufferedImage loadAndScale(String resourcePath, int scale, float saturationBoost) {
		InputStream stream = getClass().getResourceAsStream(resourcePath);
		if (stream == null) {
			return null;
		}
		try {
			BufferedImage tileImage = ImageIO.read(stream);
			if (tileImage == null) {
				return null;
			}
			int tileWidth = tileImage.getWidth() * scale;
			int tileHeight = tileImage.getHeight() * scale;
			BufferedImage scaled = new BufferedImage(tileWidth, tileHeight, BufferedImage.TYPE_INT_ARGB);
			Graphics2D g2d = scaled.createGraphics();
			g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
			g2d.drawImage(tileImage, 0, 0, tileWidth, tileHeight, null);
			g2d.dispose();

			if (saturationBoost != 1.0f) {
				boostSaturation(scaled, saturationBoost);
			}
			return scaled;
		} catch (Exception e) {
			return null;
		}
	}

	private static void boostSaturation(BufferedImage img, float boost) {
		for (int y = 0; y < img.getHeight(); y++) {
			for (int x = 0; x < img.getWidth(); x++) {
				int argb = img.getRGB(x, y);
				int a = (argb >> 24) & 0xFF;
				int r = (argb >> 16) & 0xFF;
				int g = (argb >> 8) & 0xFF;
				int b = argb & 0xFF;
				float[] hsb = Color.RGBtoHSB(r, g, b, null);
				hsb[1] = Math.min(1.0f, hsb[1] * boost);
				int rgb = Color.HSBtoRGB(hsb[0], hsb[1], hsb[2]);
				img.setRGB(x, y, (a << 24) | (rgb & 0x00FFFFFF));
			}
		}
	}

	@Override
	public void paint(Graphics2D g, int width, int height) {
		if (scaledTile == null) {
			return;
		}
		int tileWidth = scaledTile.getWidth();
		int tileHeight = scaledTile.getHeight();
		for (int x = 0; x < width; x += tileWidth) {
			for (int y = 0; y < height; y += tileHeight) {
				g.drawImage(scaledTile, x, y, null);
			}
		}
		if (darknessAlpha > 0f) {
			g.setColor(new Color(0, 0, 0, Math.round(darknessAlpha * 255)));
			g.fillRect(0, 0, width, height);
		}
	}

}
