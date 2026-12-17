import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// The AI's `github` tool (port of Android `Tools.github`): list_repos, read_repo_tree, read_file, list_commits,
/// list_issues, list_pulls (read), create_issue, write_file, commit_files (write: the AI must say exactly what it will do
/// and get a yes first, then call with confirmed=true; the app also shows its own confirmation). Uses the user's
/// GitHub token from the Keychain.
struct GitHubService {
    var session: URLSession = .shared
    var token: String

    enum GHError: Error, CustomStringConvertible {
        case noToken, http(Int, String)
        var description: String {
            switch self {
            case .noToken: return "No GitHub token is saved. Add one in Settings > GitHub (a fine-grained token with Contents read/write on your repos)."
            case .http(let c, let m): return "GitHub answered HTTP \(c)" + (m.isEmpty ? "" : ": " + m)
            }
        }
    }

    static let writeActions: Set<String> = ["create_issue", "write_file", "commit_files"]

    func call(_ method: String, _ path: String, body: JSONValue? = nil) async throws -> JSONValue {
        if token.isEmpty { throw GHError.noToken }
        guard let url = URL(string: "https://api.github.com" + path) else { throw GHError.http(0, "bad path") }
        var req = URLRequest(url: url, timeoutInterval: 30)
        req.httpMethod = method
        req.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
        req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        req.setValue("2022-11-28", forHTTPHeaderField: "X-GitHub-Api-Version")
        if let b = body {
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.httpBody = try JSONEncoder().encode(b)
        }
        let (d, r) = try await session.data(for: req)
        let code = (r as? HTTPURLResponse)?.statusCode ?? 0
        let j = JSONValue.parse(d) ?? .null
        if code >= 400 { throw GHError.http(code, j.optString("message")) }
        return j
    }

    /// Resolves "repo" or "owner/repo" against the token's login.
    func fullName(_ repo: String) async throws -> String {
        let r = repo.trimmingCharacters(in: .whitespaces)
        if r.contains("/") { return r }
        let me = try await call("GET", "/user")
        return me.optString("login") + "/" + r
    }

    /// Runs one tool action and returns text for the AI.
    func run(_ a: JSONValue) async -> String {
        let action = a.optString("action")
        do {
            if GitHubService.writeActions.contains(action) && !a.optBool("confirmed", false) {
                return "Write action \(action): tell the user exactly what you'll do (repo, branch, files, message) and get a yes first, then call again with confirmed=true."
            }
            switch action {
            case "list_repos":
                let j = try await call("GET", "/user/repos?per_page=50&sort=updated")
                return (j.array ?? []).map { "\($0.optString("full_name"))\($0.optBool("private", false) ? " (private)" : "") - \($0.optString("description"))" }
                    .joined(separator: "\n")
            case "read_repo_tree":
                let repo = try await fullName(a.optString("repo"))
                let path = a.optString("path")
                let branch = a.optString("branch")
                let j = try await call("GET", "/repos/\(repo)/contents/\(enc(path))" + (branch.isEmpty ? "" : "?ref=\(enc(branch))"))
                return (j.array ?? []).map { "\($0.optString("type") == "dir" ? "[dir] " : "")\($0.optString("path"))" }.joined(separator: "\n")
            case "read_file":
                let repo = try await fullName(a.optString("repo"))
                let branch = a.optString("branch")
                let j = try await call("GET", "/repos/\(repo)/contents/\(enc(a.optString("path")))" + (branch.isEmpty ? "" : "?ref=\(enc(branch))"))
                let b64 = j.optString("content").replacingOccurrences(of: "\n", with: "")
                let text = Data(base64Encoded: b64).map { String(decoding: $0, as: UTF8.self) } ?? ""
                return text.count > 20_000 ? String(text.prefix(20_000)) + "\n…[clipped]" : text
            case "list_commits":
                let repo = try await fullName(a.optString("repo"))
                let n = min(30, max(1, a.optInt("count", 10)))
                let branch = a.optString("branch")
                let j = try await call("GET", "/repos/\(repo)/commits?per_page=\(n)" + (branch.isEmpty ? "" : "&sha=\(enc(branch))"))
                return (j.array ?? []).map { c in
                    let msg = c["commit"]?.optString("message").components(separatedBy: "\n").first ?? ""
                    return "\(c.optString("sha").prefix(7)) \(c["commit"]?["author"]?.optString("date") ?? "") \(msg)"
                }.joined(separator: "\n")
            case "list_issues", "list_pulls":
                let repo = try await fullName(a.optString("repo"))
                let j = try await call("GET", "/repos/\(repo)/\(action == "list_pulls" ? "pulls" : "issues")?state=open&per_page=30")
                return (j.array ?? []).map { "#\($0.optInt("number", 0)) \($0.optString("title"))" }.joined(separator: "\n")
            case "create_issue":
                let repo = try await fullName(a.optString("repo"))
                let j = try await call("POST", "/repos/\(repo)/issues", body: ["title": .string(a.optString("title")), "body": .string(a.optString("body"))])
                return "Created issue #\(j.optInt("number", 0)): \(j.optString("html_url"))"
            case "write_file":
                let repo = try await fullName(a.optString("repo"))
                let path = a.optString("path")
                let branch = a.optString("branch")
                var sha: String?
                if let existing = try? await call("GET", "/repos/\(repo)/contents/\(enc(path))" + (branch.isEmpty ? "" : "?ref=\(enc(branch))")) {
                    sha = existing.optString("sha")
                }
                var body: [String: JSONValue] = ["message": .string(a.optString("message", "Update \(path)")),
                                                 "content": .string(Data(a.optString("content").utf8).base64EncodedString())]
                if !branch.isEmpty { body["branch"] = .string(branch) }
                if let s = sha, !s.isEmpty { body["sha"] = .string(s) }
                let j = try await call("PUT", "/repos/\(repo)/contents/\(enc(path))", body: .object(body))
                return "Committed \(path): \(j["commit"]?.optString("html_url") ?? "")"
            case "commit_files":
                return try await commitFiles(a)
            default:
                return "Unknown github action \(action)."
            }
        } catch {
            return "\(error)"
        }
    }

    /// Several files in one commit through the Git Data API (a push).
    private func commitFiles(_ a: JSONValue) async throws -> String {
        let repo = try await fullName(a.optString("repo"))
        var branch = a.optString("branch")
        if branch.isEmpty { branch = try await call("GET", "/repos/\(repo)").optString("default_branch", "main") }
        let ref = try await call("GET", "/repos/\(repo)/git/ref/heads/\(enc(branch))")
        let parent = ref["object"]?.optString("sha") ?? ""
        let baseTree = try await call("GET", "/repos/\(repo)/git/commits/\(parent)")["tree"]?.optString("sha") ?? ""
        var entries: [JSONValue] = []
        for f in a["files"]?.array ?? [] {
            entries.append(["path": .string(f.optString("path")), "mode": "100644", "type": "blob", "content": .string(f.optString("content"))])
        }
        if entries.isEmpty { return "commit_files needs files: [{path, content}]." }
        let tree = try await call("POST", "/repos/\(repo)/git/trees", body: ["base_tree": .string(baseTree), "tree": .array(entries)])
        let commit = try await call("POST", "/repos/\(repo)/git/commits",
                                    body: ["message": .string(a.optString("message", "Update files")), "tree": .string(tree.optString("sha")),
                                           "parents": [.string(parent)]])
        _ = try await call("PATCH", "/repos/\(repo)/git/refs/heads/\(enc(branch))", body: ["sha": .string(commit.optString("sha"))])
        return "Pushed \(entries.count) file(s) to \(repo)@\(branch): \(commit.optString("sha").prefix(7))"
    }

    private func enc(_ s: String) -> String {
        s.addingPercentEncoding(withAllowedCharacters: CharacterSet.urlPathAllowed) ?? s
    }

    static var spec: ToolSpec {
        ToolSpec(name: "github", description: "Git and GitHub: see and work on the user's GitHub repositories (code, commits, branches, issues, "
            + "pull requests, pushing changes). Read actions: list_repos, read_repo_tree, read_file, list_commits, list_issues, list_pulls. "
            + "Write actions: create_issue, write_file (one file, one commit), commit_files (several files in one commit): say exactly what "
            + "you'll do and get a yes first, then call with confirmed=true.",
                 parameters: ["type": "object", "properties": [
                    "action": ["type": "string", "description": "list_repos, read_repo_tree, read_file, list_commits, list_issues, list_pulls, create_issue, write_file, commit_files"],
                    "repo": ["type": "string", "description": "Repo name or owner/name"],
                    "path": ["type": "string", "description": "File path, or folder for read_repo_tree"],
                    "branch": ["type": "string", "description": "Branch (default branch when empty)"],
                    "title": ["type": "string"], "body": ["type": "string"], "content": ["type": "string"], "message": ["type": "string"],
                    "count": ["type": "number"], "confirmed": ["type": "boolean"],
                    "files": ["type": "array", "description": "For commit_files", "items": ["type": "object", "properties": [
                        "path": ["type": "string"], "content": ["type": "string"]]]],
                 ], "required": ["action"]])
    }
}
