package obs07.photonics.runtime;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import net.coderbot.iris.texture.pbr.PBRAtlasTexture;
import net.coderbot.iris.texture.pbr.PBRTextureManager;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import obs07.photonics.core.Boot;
import obs07.photonics.rt.AnimatedTexel;

// Animated sprites read from their frames in memory: the GPU atlas only holds the current frame.
final class AnimatedSprites {

    private final List<TextureAtlasSprite> sprites = new ArrayList<>();
    private final boolean specular;

    private AnimatedSprites(boolean specular) {
        this.specular = specular;
    }

    // null when the atlas has no animated sprite or they cannot be found
    static AnimatedSprites of(ITextureObject blocks, boolean specular) {
        AnimatedSprites found = new AnimatedSprites(specular);
        try {
            if (specular) {
                Object atlas = PBRTextureManager.INSTANCE.getOrLoadHolder(blocks.getGlTextureId()).getSpecularTexture();
                // no specular atlas: no emissive texture to read
                if (!(atlas instanceof PBRAtlasTexture)) return null;
                Object map = field(PBRAtlasTexture.class, "sprites").get(atlas);
                if (map instanceof java.util.Map) found.add(((java.util.Map<?, ?>) map).values());
            } else if (blocks instanceof TextureMap) {
                Field list;
                try {
                    list = field(TextureMap.class, "listAnimatedSprites");
                } catch (NoSuchFieldException e) {
                    list = field(TextureMap.class, "field_94258_i");
                }
                found.add((Collection<?>) list.get(blocks));
            }
        } catch (Throwable t) {
            Boot.LOG.info("Animated {} textures are read as they are drawn at the moment ({})", specular ? "emissive" : "block", t.toString());
            return null;
        }
        return found.sprites.isEmpty() ? null : found;
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException e) {
                // in a parent class
            }
        }
        throw new NoSuchFieldException(name);
    }

    private void add(Collection<?> all) {
        if (all == null) return;
        for (Object o : all) {
            if (o instanceof TextureAtlasSprite && ((TextureAtlasSprite) o).getFrameCount() > 1) sprites.add((TextureAtlasSprite) o);
        }
    }

    // Writes the average texels over a tile read from the atlas (texels as AtlasReader keeps them: A B G R from the
    // high byte down), at (x, y) in the atlas, w x h of it filled, size texels a row.
    void overlay(int[] tile, int size, int x, int y, int w, int h) {
        for (TextureAtlasSprite sprite : sprites) {
            int sx = sprite.getOriginX(), sy = sprite.getOriginY(), sw = sprite.getIconWidth(), sh = sprite.getIconHeight();
            int x0 = Math.max(x, sx), y0 = Math.max(y, sy), x1 = Math.min(x + w, sx + sw), y1 = Math.min(y + h, sy + sh);
            if (x0 >= x1 || y0 >= y1) continue;
            int count = sprite.getFrameCount();
            int[][] frames = new int[count][];
            boolean whole = true;
            for (int f = 0; f < count && whole; f++) {
                int[][] levels = sprite.getFrameTextureData(f);
                frames[f] = levels != null && levels.length > 0 ? levels[0] : null;
                whole = frames[f] != null && frames[f].length >= sw * sh;
            }
            if (!whole) continue;
            for (int ty = y0; ty < y1; ty++) {
                for (int tx = x0; tx < x1; tx++) {
                    tile[(tx - x) + size * (ty - y)] = AnimatedTexel.average(frames, (tx - sx) + sw * (ty - sy), specular);
                }
            }
        }
    }
}
