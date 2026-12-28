package com.ca.tunaro.utils;

/**
 * Pure layout rules for a search row's playlist dots: at most {@link #MAX_DOTS} playlist
 * covers, then a "+N" circle counting every remaining membership (live and past).
 */
public final class PlaylistDots {

    public static final int MAX_DOTS = 3;

    // Spotify CDN album-art ids: 640px and 300px variants, and the 64px one.
    private static final String ALBUM_640 = "ab67616d0000b273";
    private static final String ALBUM_300 = "ab67616d00001e02";
    private static final String ALBUM_64 = "ab67616d00004851";
    private static final String MOSAIC_HOST = "mosaic.scdn.co/";

    private PlaylistDots() {}

    /** Cover dots to draw for {@code memberships} playlists. */
    public static int visibleDots(int memberships) {
        return Math.max(0, Math.min(memberships, MAX_DOTS));
    }

    /** The N of the "+N" circle, or 0 when every membership has its own dot. */
    public static int overflow(int memberships) {
        return Math.max(0, memberships - MAX_DOTS);
    }

    /** "+N" label text, or null when there is no overflow. */
    public static String overflowLabel(int memberships) {
        int n = overflow(memberships);
        return n > 0 ? "+" + n : null;
    }

    /**
     * The smallest variant of a Spotify playlist cover URL where the CDN naming is known
     * (mosaics and album-art covers); other URLs are returned unchanged and rely on Glide
     * downsampling.
     */
    public static String smallImageUrl(String url) {
        if (url == null) return null;
        int mosaic = url.indexOf(MOSAIC_HOST);
        if (mosaic >= 0) {
            int sizeStart = mosaic + MOSAIC_HOST.length();
            int sizeEnd = url.indexOf('/', sizeStart);
            if (sizeEnd > sizeStart && isDigits(url, sizeStart, sizeEnd)) {
                return url.substring(0, sizeStart) + "60" + url.substring(sizeEnd);
            }
            return url;
        }
        if (url.contains(ALBUM_640)) return url.replace(ALBUM_640, ALBUM_64);
        if (url.contains(ALBUM_300)) return url.replace(ALBUM_300, ALBUM_64);
        return url;
    }

    private static boolean isDigits(String s, int from, int to) {
        for (int i = from; i < to; i++) {
            if (!Character.isDigit(s.charAt(i))) return false;
        }
        return true;
    }
}
