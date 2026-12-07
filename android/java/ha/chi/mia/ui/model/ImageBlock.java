package ha.chi.mia.ui.model;

/** 图片块（携带网关窥探的宽高比防加载跳动与缺图兜底标记）。 */
public record ImageBlock(
    String blockId,
    String msgId,
    String role,
    String path,
    String url,
    String alt,
    int width,
    int height,
    boolean missing
) implements UiBlock {
    public ImageBlock {
        blockId = UiBlock.safe(blockId);
        msgId = UiBlock.safe(msgId);
        role = UiBlock.safe(role);
        path = UiBlock.safe(path);
        url = UiBlock.safe(url);
        alt = UiBlock.safe(alt);
        width = Math.max(0, width);
        height = Math.max(0, height);
    }

    @Override public String blockType() { return "image"; }

    @Override
    public String fallbackPlainText() {
        String label = !alt.isEmpty() ? alt : (!path.isEmpty() ? path : url);
        return "[图片] " + label;
    }

    public String sourceKey() {
        return !path.isEmpty() ? path : url;
    }
}
