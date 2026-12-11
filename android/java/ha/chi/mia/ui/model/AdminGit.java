package ha.chi.mia.ui.model;

import java.util.Map;

import ha.chi.mia.ui.model.AdminRequest.Call;
import ha.chi.mia.ui.model.AdminRequest.Op;

final class AdminGit {
    private AdminGit() {}

    static Call route(Op op, Map<String, Object> a, String cwd) {
        String q = "?dir=" + AdminValues.encode(cwd);
        return switch (op) {
            case GIT_STATUS -> AdminRequest.read(op, a, "/api/git/status" + q);
            case GIT_BRANCHES -> AdminRequest.read(op, a, "/api/git/branches" + q);
            case GIT_LOG -> {
                AdminValues.fields(a, "skip");
                yield AdminRequest.get(op, "/api/git/log" + q + "&n=40&skip=" + AdminValues.integer(a.get("skip"), 0, 100000));
            }
            case GIT_DIFF -> {
                AdminValues.fields(a, "file", "commit");
                String f = AdminValues.relative(a.get("file"), false, false);
                String c = AdminValues.text(a.get("commit"), 64, false, true);
                if (!c.isEmpty()) c = hash(c);
                yield AdminRequest.get(op, "/api/git/diff" + q + "&file=" + AdminValues.encode(f) + "&commit=" + c);
            }
            case GIT_SHOW -> {
                AdminValues.fields(a, "commit");
                yield AdminRequest.get(op, "/api/git/show" + q + "&commit=" + hash(a.get("commit")));
            }
            case GIT_INIT -> plain(op, a, "/api/git/init", cwd);
            case GIT_FETCH -> plain(op, a, "/api/git/fetch", cwd);
            case GIT_PULL -> plain(op, a, "/api/git/pull", cwd);
            case GIT_PUSH -> plain(op, a, "/api/git/push", cwd);
            case GIT_SWITCH, GIT_CREATE_BRANCH -> {
                AdminValues.fields(a, "branch");
                yield AdminRequest.post(op, "/api/git/switch", Map.of("dir", cwd, "branch", AdminValues.branch(a.get("branch")),
                    "create", op == Op.GIT_CREATE_BRANCH));
            }
            case GIT_COMMIT -> {
                AdminValues.fields(a, "message", "files");
                yield AdminRequest.post(op, "/api/git/commit", Map.of("dir", cwd, "files", AdminValues.gitFiles(a.get("files")),
                    "message", AdminValues.bodyText(a.get("message"), 4096, false).trim()));
            }
            case GIT_DISCARD -> {
                AdminValues.fields(a, "file");
                yield AdminRequest.post(op, "/api/git/discard", Map.of("dir", cwd, "file", AdminValues.relative(a.get("file"), false, false)));
            }
            case GIT_IDENTITY -> {
                AdminValues.fields(a, "name", "email");
                String name = AdminValues.trimmed(a.get("name"), 100, false);
                String email = AdminValues.match(a.get("email"), 200, "[^<>@\\s]+@[^<>@\\s]+");
                AdminValues.need(name.indexOf('<') < 0 && name.indexOf('>') < 0);
                yield AdminRequest.post(op, "/api/git/identity", Map.of("dir", cwd, "name", name, "email", email));
            }
            default -> throw AdminValues.invalid();
        };
    }
    private static String hash(Object value) { return AdminValues.match(value, 64, "[a-fA-F0-9]{40}|[a-fA-F0-9]{64}"); }
    private static Call plain(Op op, Map<String, Object> a, String path, String cwd) {
        AdminValues.fields(a);
        return AdminRequest.post(op, path, Map.of("dir", cwd));
    }
}
