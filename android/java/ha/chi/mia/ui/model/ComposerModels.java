package ha.chi.mia.ui.model;

import java.util.List;

/**
 * 纯 JVM 原生输入框、草稿/lost 槽、附件与模型额度不可变模型（零 Android 依赖）。
 */
public final class ComposerModels {
    public static final long BIG_ATTACH_BYTES = 20L << 20;
    public static final long LOST_KEEP_MS = 7L * 24L * 3600L * 1000L;

    private ComposerModels() {}

    public record AttachmentItem(String path, String name, String kind, long size, boolean big) {
        public AttachmentItem {
            path = UiBlock.safe(path);
            name = name == null || name.isEmpty() ? ComposerTextUtil.basename(path) : name;
            kind = kind == null || kind.isEmpty() ? (ComposerTextUtil.isImagePath(path) ? "image" : "other") : kind;
            size = Math.max(0L, size);
        }

        public boolean isBig() {
            return big || size > BIG_ATTACH_BYTES;
        }

        public boolean isImage() {
            return "image".equals(kind) || ComposerTextUtil.isImagePath(path);
        }
    }

    public record LostSlot(String text, List<AttachmentItem> attachments, long at, String idem) {
        public LostSlot {
            text = UiBlock.safe(text);
            attachments = attachments == null ? List.of() : List.copyOf(attachments);
            idem = UiBlock.safe(idem);
        }

        public boolean isAlive(long nowMs) {
            return !text.isEmpty() && (nowMs - at) < LOST_KEEP_MS;
        }
    }

    public record DraftSlot(String text, List<AttachmentItem> attachments, long at, LostSlot lost) {
        public DraftSlot {
            text = UiBlock.safe(text);
            attachments = attachments == null ? List.of() : List.copyOf(attachments);
        }

        public boolean isEmpty(long nowMs) {
            return text.trim().isEmpty() && attachments.isEmpty() && (lost == null || !lost.isAlive(nowMs));
        }
    }

    public record SlashCommandItem(String name, String cat, String desc, String hint, boolean custom) {
        public SlashCommandItem {
            name = UiBlock.safe(name);
            cat = UiBlock.safe(cat);
            desc = UiBlock.safe(desc);
            hint = UiBlock.safe(hint);
        }
    }

    public record FileEntryItem(String name, boolean dir, long size) {
        public FileEntryItem {
            name = UiBlock.safe(name);
            size = Math.max(0L, size);
        }
    }

    public record ModelItem(String id, String name, int contextWindow, boolean supportsImage, boolean configured) {
        public ModelItem {
            id = UiBlock.safe(id);
            name = UiBlock.safe(name);
            contextWindow = Math.max(0, contextWindow);
        }
    }

    public record ProviderBrief(
        String id,
        String label,
        String labelEn,
        boolean usable,
        boolean hidden,
        String keyMode,
        String defaultModel
    ) {
        public ProviderBrief {
            id = UiBlock.safe(id);
            label = UiBlock.safe(label);
            labelEn = UiBlock.safe(labelEn);
            keyMode = UiBlock.safe(keyMode);
            defaultModel = UiBlock.safe(defaultModel);
        }
    }

    public record SessionModelInfo(
        String provider,
        String model,
        String defaultModel,
        String effort,
        String effortRun,
        boolean own,
        String inheritedProvider,
        String inheritedModel,
        String inheritedEffort
    ) {
        public static final SessionModelInfo EMPTY = new SessionModelInfo("", "", "", "", "", false, "", "", "");

        public SessionModelInfo {
            provider = UiBlock.safe(provider);
            model = UiBlock.safe(model);
            defaultModel = UiBlock.safe(defaultModel);
            effort = UiBlock.safe(effort);
            effortRun = UiBlock.safe(effortRun);
            inheritedProvider = UiBlock.safe(inheritedProvider);
            inheritedModel = UiBlock.safe(inheritedModel);
            inheritedEffort = UiBlock.safe(inheritedEffort);
        }

        public String effectiveModelName() {
            if (!model.isEmpty()) return model;
            if (!defaultModel.isEmpty()) return defaultModel;
            return "默认";
        }
    }

    public record ModelsCatalog(
        String provider,
        String current,
        String defaultModel,
        String effort,
        boolean nativeModels,
        List<String> effortLevels,
        List<ModelItem> models,
        List<ProviderBrief> providers,
        int contextWindow,
        int compactLine
    ) {
        public ModelsCatalog(
            String provider,
            String current,
            String defaultModel,
            String effort,
            boolean nativeModels,
            List<String> effortLevels,
            List<ModelItem> models,
            List<ProviderBrief> providers
        ) {
            this(provider, current, defaultModel, effort, nativeModels, effortLevels, models, providers, 0, 0);
        }

        public ModelsCatalog {
            provider = UiBlock.safe(provider);
            current = UiBlock.safe(current);
            defaultModel = UiBlock.safe(defaultModel);
            effort = UiBlock.safe(effort);
            effortLevels = effortLevels == null ? List.of() : List.copyOf(effortLevels);
            models = models == null ? List.of() : List.copyOf(models);
            providers = providers == null ? List.of() : List.copyOf(providers);
            contextWindow = Math.max(0, contextWindow);
            compactLine = Math.max(0, compactLine);
        }
    }

    public record QuotaBrief(String shortLabel, String detail, double percent, boolean warn) {
        public static final QuotaBrief EMPTY = new QuotaBrief("", "", -1.0, false);

        public QuotaBrief {
            shortLabel = UiBlock.safe(shortLabel);
            detail = UiBlock.safe(detail);
        }

        public boolean hasData() {
            return !shortLabel.isEmpty();
        }
    }

    public record CompletionMatch(String mode, int tokenStart, int tokenEnd, String query) {}

    public record ReplaceResult(String text, int nextCaret) {}
}
