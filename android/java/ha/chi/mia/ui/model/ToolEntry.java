package ha.chi.mia.ui.model;

/** 工具组内的单个步骤条目（思考 / 工具调用 / 钩子上下文）。 */
public record ToolEntry(
    String id,
    String kind,
    String name,
    String summary,
    String inputPreview,
    String outputPreview,
    String status
) {
    public ToolEntry {
        id = id == null ? "" : id;
        kind = kind == null ? "tool" : kind;
        name = name == null ? "" : name;
        summary = summary == null ? "" : summary;
        inputPreview = inputPreview == null ? "" : inputPreview;
        outputPreview = outputPreview == null ? "" : outputPreview;
        status = status == null ? "done" : status;
    }

    public ToolEntry withResult(boolean ok, boolean cancelled, String output) {
        String st = cancelled ? "cancelled" : (ok ? "done" : "error");
        return new ToolEntry(id, kind, name, summary, inputPreview, output == null ? "" : output, st);
    }
}
