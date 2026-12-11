package ha.chi.mia;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Build;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Set;

/**
 * API 28+ ImageDecoder 统一解码与上传前 HEIF/HEIC/AVIF → JPEG 转码辅助。
 * - 纯 JVM 可测部分：ISO BMFF ftyp 品牌嗅探、候选图片判定、扩展名改写、等比缩放计算；
 * - Android 运行时部分：一律使用 ALLOCATOR_SOFTWARE（兼容 Canvas/Bitmap.compress），自动应用 EXIF/irot 旋转。
 */
public final class ImageTranscode {
    private static final long MAX_TRANSCODE_BYTES = 64L << 20;
    private static final int MAX_UPLOAD_DIM = 4096;
    private static final int MAX_DECODE_DIM = 32768;
    private static final long MAX_DECODE_PIXELS = 120_000_000L;
    private static final int JPEG_QUALITY = 90;

    private static final Set<String> CANDIDATE_EXT = Set.of(
        "", "png", "jpg", "jpeg", "gif", "webp", "heic", "heif", "avif", "bmp"
    );
    private static final Set<String> VIDEO_MAJORS = Set.of(
        "mp41", "mp42", "qt  ", "m4v ", "m4a ", "3gp4", "3gp5", "3gp6", "3g2a", "f4v "
    );
    private static final Set<String> AVIF_BRANDS = Set.of("avif", "avis");
    private static final Set<String> HEIF_BRANDS = Set.of(
        "heic", "heix", "heim", "heis", "hevc", "hevx", "hevm", "hevs", "mif1", "msf1"
    );
    private static final Set<String> HEIF_COMPAT = Set.of(
        "heic", "heix", "heim", "heis", "hevm", "hevs", "mif1"
    );

    public record PreparedUpload(File file, String displayName, String shaHex, long totalBytes) {}

    private ImageTranscode() {}

    /** 纯 JVM 嗅探 ISO BMFF ftyp 头（major + compatible brands），返回 "heif" / "avif" 或 null。 */
    public static String sniffFtypFormat(byte[] head, int len) {
        if (head == null || len < 12) return null;
        int avail = Math.min(head.length, len);
        if (avail < 12 || head[4] != 'f' || head[5] != 't' || head[6] != 'y' || head[7] != 'p') return null;
        long boxSize = ((head[0] & 0xFFL) << 24) | ((head[1] & 0xFFL) << 16)
            | ((head[2] & 0xFFL) << 8) | (head[3] & 0xFFL);
        int end = (boxSize >= 12 && boxSize < avail) ? (int) boxSize : avail;
        String major = brand4(head, 8);
        if (VIDEO_MAJORS.contains(major)) return null;
        if (AVIF_BRANDS.contains(major)) return "avif";
        if (HEIF_BRANDS.contains(major)) return "heif";
        boolean miaf = "miaf".equals(major);
        String found = null;
        for (int off = 16; off + 4 <= end; off += 4) {
            String cb = brand4(head, off);
            if ("avif".equals(cb) || (miaf && "avis".equals(cb))) return "avif";
            if (HEIF_COMPAT.contains(cb) || (miaf && HEIF_BRANDS.contains(cb))) found = "heif";
        }
        return found;
    }

    /** 仅对图片扩展名、无扩展名或 image/* MIME 的上传文件做头嗅探，避免误碰视频/文档。 */
    public static boolean isImageCandidate(String displayName, String mime) {
        if (mime != null && mime.toLowerCase(Locale.ROOT).startsWith("image/")) return true;
        String ext = extensionOf(displayName);
        return CANDIDATE_EXT.contains(ext);
    }

    /** 将上传文件名扩展名替换为 .jpg（保留原有主名）。 */
    public static String replaceExtensionWithJpg(String displayName) {
        String s = displayName == null ? "" : displayName.trim();
        if (s.isEmpty()) return "image.jpg";
        int dot = s.lastIndexOf('.');
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (dot > slash + 1) return s.substring(0, dot) + ".jpg";
        if (dot == slash + 1) return "image.jpg";
        return s + ".jpg";
    }

    /** 等比缩放到不超过 maxW × maxH（不放大原图）。 */
    public static int[] fitWithin(int srcW, int srcH, int maxW, int maxH) {
        if (srcW <= 0 || srcH <= 0) return new int[] { 1, 1 };
        int limW = maxW > 0 ? maxW : srcW;
        int limH = maxH > 0 ? maxH : srcH;
        if (srcW <= limW && srcH <= limH) return new int[] { srcW, srcH };
        float scale = Math.min((float) limW / srcW, (float) limH / srcH);
        return new int[] {
            Math.max(1, Math.round(srcW * scale)),
            Math.max(1, Math.round(srcH * scale))
        };
    }

    /** 上传前若内容实为 HEIF/HEIC/AVIF 且系统支持 ImageDecoder（API 28+），转码为标准 JPEG。失败返回 null 回退原文件。 */
    public static PreparedUpload maybeTranscodeToJpeg(Context ctx, Uri uri, File part, String displayName, long totalBytes) {
        if (Build.VERSION.SDK_INT < 28 || part == null || !part.isFile()) return null;
        if (totalBytes <= 0 || totalBytes > MAX_TRANSCODE_BYTES) return null;
        String mime = null;
        if (ctx != null && uri != null) {
            try { mime = ctx.getContentResolver().getType(uri); }
            catch (Exception ignored) { /* ContentProvider 查询 MIME 失败时按文件名兜底 */ }
        }
        if (!isImageCandidate(displayName, mime)) return null;
        byte[] head = readHead(part, 64);
        if (sniffFtypFormat(head, head.length) == null) return null;

        File jpgPart = new File(part.getParentFile(), part.getName() + ".jpg");
        Bitmap bmp = null;
        try {
            ImageDecoder.Source source = ImageDecoder.createSource(part);
            bmp = ImageDecoder.decodeBitmap(source, (decoder, info, src) -> {
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                if (w <= 0 || h <= 0 || w > MAX_DECODE_DIM || h > MAX_DECODE_DIM || (long) w * h > MAX_DECODE_PIXELS) {
                    throw new IllegalArgumentException("image dimensions out of bounds");
                }
                int[] sz = fitWithin(w, h, MAX_UPLOAD_DIM, MAX_UPLOAD_DIM);
                if (sz[0] < w || sz[1] < h) decoder.setTargetSize(sz[0], sz[1]);
            });
            if (bmp == null) return null;
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            boolean ok;
            try (OutputStream raw = new FileOutputStream(jpgPart);
                 DigestOutputStream dos = new DigestOutputStream(new BufferedOutputStream(raw, 32768), md)) {
                ok = bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, dos);
                dos.flush();
            }
            if (!ok || jpgPart.length() < 4) {
                deleteQuiet(jpgPart);
                return null;
            }
            byte[] magic = readHead(jpgPart, 3);
            if (magic.length < 3 || (magic[0] & 0xFF) != 0xFF || (magic[1] & 0xFF) != 0xD8 || (magic[2] & 0xFF) != 0xFF) {
                deleteQuiet(jpgPart);
                return null;
            }
            deleteQuiet(part);
            return new PreparedUpload(jpgPart, replaceExtensionWithJpg(displayName), hexBytes(md.digest()), jpgPart.length());
        } catch (Throwable ignored) {
            /* HEIF/AVIF 转码失败或内存不足时安全回退原文件上传，不阻断用户操作 */
            deleteQuiet(jpgPart);
            return null;
        } finally {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
        }
    }

    /** API 28+ 内存字节解码（支持 HEIC/HEIF/AVIF 且自动应用 EXIF/irot 旋转），非 OOM 失败返回 null 交由调用方回退。 */
    public static Bitmap decodeBytes(byte[] data, int reqW, int reqH, boolean lowRam) {
        if (Build.VERSION.SDK_INT < 28 || data == null || data.length == 0) return null;
        try {
            ImageDecoder.Source source = ImageDecoder.createSource(ByteBuffer.wrap(data));
            return ImageDecoder.decodeBitmap(source, (decoder, info, src) -> {
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                if (lowRam) decoder.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM);
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                if (w > 0 && h > 0) {
                    int[] sz = fitWithin(w, h, reqW, reqH);
                    if (sz[0] < w || sz[1] < h) decoder.setTargetSize(sz[0], sz[1]);
                }
            });
        } catch (OutOfMemoryError oom) {
            throw oom;
        } catch (Throwable ignored) {
            /* 交由 BitmapFactory 路径兜底 */
            return null;
        }
    }

    /** API 28+ 本地文件缩略图解码（用于输入框附件条等本地文件预览）。 */
    public static Bitmap decodeFile(File file, int targetPx) {
        if (Build.VERSION.SDK_INT < 28 || file == null || !file.isFile() || targetPx <= 0) return null;
        try {
            ImageDecoder.Source source = ImageDecoder.createSource(file);
            return ImageDecoder.decodeBitmap(source, (decoder, info, src) -> {
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                if (w > 0 && h > 0) {
                    int[] sz = fitWithin(w, h, targetPx, targetPx);
                    if (sz[0] < w || sz[1] < h) decoder.setTargetSize(sz[0], sz[1]);
                }
            });
        } catch (Throwable ignored) {
            /* 交由 BitmapFactory 兜底 */
            return null;
        }
    }

    /** API 28+ Content Uri 头像解码（支持 HEIC/HEIF 头像并自动旋转 + 防维度炸弹）。 */
    public static Bitmap decodeUri(Context ctx, Uri uri, int maxDim) {
        if (Build.VERSION.SDK_INT < 28 || ctx == null || uri == null || maxDim <= 0) return null;
        try {
            ImageDecoder.Source source = ImageDecoder.createSource(ctx.getContentResolver(), uri);
            return ImageDecoder.decodeBitmap(source, (decoder, info, src) -> {
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                if (w <= 0 || h <= 0 || w > 25000 || h > 25000 || (long) w * h > 100_000_000L) {
                    throw new IllegalArgumentException("avatar dimensions out of bounds");
                }
                int[] sz = fitWithin(w, h, maxDim, maxDim);
                if (sz[0] < w || sz[1] < h) decoder.setTargetSize(sz[0], sz[1]);
            });
        } catch (Throwable ignored) {
            /* 交由 BitmapFactory + ExifInterface 兜底 */
            return null;
        }
    }

    private static String brand4(byte[] b, int off) {
        char[] c = new char[4];
        for (int i = 0; i < 4; i++) {
            int v = b[off + i] & 0xFF;
            c[i] = (v >= 'A' && v <= 'Z') ? (char) (v + 32) : (char) v;
        }
        return new String(c);
    }

    private static String extensionOf(String name) {
        if (name == null) return "";
        String s = name.trim();
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        int dot = s.lastIndexOf('.');
        if (dot <= slash || dot + 1 >= s.length()) return "";
        return s.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static byte[] readHead(File f, int max) {
        byte[] buf = new byte[max];
        try (InputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < max) {
                int n = in.read(buf, off, max - off);
                if (n <= 0) break;
                off += n;
            }
            if (off == max) return buf;
            byte[] out = new byte[off];
            System.arraycopy(buf, 0, out, 0, off);
            return out;
        } catch (IOException ignored) {
            /* 读取文件头失败时按非目标格式处理 */
            return new byte[0];
        }
    }

    private static void deleteQuiet(File f) {
        if (f != null && f.exists() && !f.delete()) { /* 临时转码文件清理失败可忽略 */ }
    }

    private static String hexBytes(byte[] bytes) {
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0F];
        }
        return new String(out);
    }
}
