"""Fail-closed GitHub Actions policy for Stitch pull requests."""

import json
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from urllib.parse import urlencode


BOT = "google-labs-stitch[bot]"
CI_PATH = ".github/workflows/ci.yml"
REQUIRED_JOBS = {"Web UI Check", "Android Check & Test"}
DOCS = {
    "README.md",
    "README_ZH_CN.md",
    "README_ZH_TW.md",
    "docs/quickjs-projects.md",
    "docs/references/chat-generation-pipeline.md",
}
LOCALE = re.compile(
    r"(?:app|oauth|search|ui)/src/main/res/"
    r"values-(?:ar|de|ja|ko-rKR|ru|th|zh|zh-rTW)/strings\.xml"
)
STRING_LINE = re.compile(
    r'([ \t]*<string name="([A-Za-z0-9_.]+)">)([^<>&%@\\{}"]+)(</string>[ \t]*)'
)
SHA = re.compile(r"[0-9a-f]{40}")
MAX_FILES = 5
MAX_LINES = 120
MAX_PATCH_BYTES = 16 * 1024
MAX_BLOB_BYTES = 512 * 1024


class Ineligible(Exception):
    pass


def require(condition, reason):
    if not condition:
        raise Ineligible(reason)


def command(*args):
    return subprocess.run(args, check=True, capture_output=True).stdout


def git(*args):
    return command("git", *args)


def text_blob(revision, path):
    spec = f"{revision}:{path}"
    require(int(git("cat-file", "-s", spec)) <= MAX_BLOB_BYTES, "oversized file")
    text = git("cat-file", "blob", spec).decode("utf-8")
    require(not re.search(r"[\x00-\x08\x0b-\x1f\x7f]", text), "non-text file")
    return text


def plain_translation(before, after):
    """Allow in-place, single-line text edits of existing plain resource strings."""
    require(not re.search(r"<!DOCTYPE|<!ENTITY", before + after), "XML declaration")
    old_lines = before.split("\n")
    new_lines = after.split("\n")
    require(len(old_lines) == len(new_lines), "translation changes line count")
    roots = [ET.fromstring(text) for text in (before, after)]
    require(all(root.tag == "resources" for root in roots), "invalid resource root")
    changed_names = set()
    for old, new in zip(old_lines, new_lines):
        if old == new:
            continue
        a, b = STRING_LINE.fullmatch(old), STRING_LINE.fullmatch(new)
        require(a and b and a[1] == b[1] and a[4] == b[4], "translation changes XML syntax")
        require(a[2] not in changed_names, "ambiguous resource text")
        changed_names.add(a[2])
        for root, match in zip(roots, (a, b)):
            nodes = [node for node in root.findall("string") if node.get("name") == match[2]]
            require(
                len(nodes) == 1
                and nodes[0].attrib == {"name": match[2]}
                and len(nodes[0]) == 0
                and nodes[0].text == match[3]
                and match[3].strip()
                and not match[3].lstrip().startswith("?"),
                "translation is not plain resource text",
            )


def allowed_paths(base, head):
    require(git("merge-base", base, head).decode().strip() == base, "head lacks current master")
    diff = ("diff", "--no-ext-diff", "--no-textconv", "--no-renames", base, head)
    records = git(*diff, "--raw", "-z", "--").split(b"\0")[:-1]
    require(0 < len(records) <= MAX_FILES * 2 and len(records) % 2 == 0, "file limit")
    paths = set()
    kinds = set()
    for metadata, name in zip(records[::2], records[1::2]):
        old_mode, new_mode, _, _, status = metadata.split()
        require(
            (old_mode, new_mode, status) == (b":100644", b"100644", b"M"),
            "only edits to existing regular files are eligible",
        )
        path = name.decode("utf-8")
        if path in DOCS:
            kinds.add("documentation")
        elif LOCALE.fullmatch(path):
            kinds.add("translation")
        else:
            raise Ineligible("path outside the allowlist")
        paths.add(path)
    require(len(kinds) == 1, "documentation and translations are separate changes")
    stats = git(*diff, "--numstat", "--").splitlines()
    counts = [line.split(b"\t", 2)[:2] for line in stats]
    require(len(counts) == len(paths) and all(a.isdigit() and b.isdigit() for a, b in counts),
            "binary or unavailable line counts")
    require(0 < sum(int(a) + int(b) for a, b in counts) <= MAX_LINES, "line limit")
    require(len(git(*diff, "--unified=0", "--")) <= MAX_PATCH_BYTES, "patch size limit")
    for path in sorted(paths):
        before, after = text_blob(base, path), text_blob(head, path)
        if kinds == {"translation"}:
            plain_translation(before, after)
    return paths


class GitHub:
    def __init__(self, repo):
        self.repo = repo
        self.prefix = f"repos/{repo}/"
        metadata = json.loads(command("gh", "api", f"repos/{repo}"))
        require(metadata["default_branch"] == "master", "master is not the default branch")
        self.id = metadata["id"]

    def api(self, path, *args):
        return json.loads(command("gh", "api", self.prefix + path, *args))

    def pages(self, path, *, key=None, limit=None, **params):
        query = urlencode({"per_page": 100, **params})
        pages = self.api(f"{path}?{query}", "--paginate", "--slurp")
        require(isinstance(pages, list) and bool(pages), "list response unavailable")
        rows = [row for page in pages for row in (page[key] if key else page)]
        require(not key or all(page["total_count"] == len(rows) for page in pages),
                "incomplete list response")
        require(limit is None or len(rows) < limit, "list may be truncated")
        return rows

    def master(self):
        sha = self.api("git/ref/heads/master")["object"]["sha"]
        require(SHA.fullmatch(sha), "master SHA unavailable")
        return sha

    def ci_runs(self, branch):
        return self.pages("actions/workflows/ci.yml/runs", key="workflow_runs", limit=1000,
                          branch=branch, event="pull_request")


def stitch_head(pr, repo_id, number, *, merge):
    head = pr["head"]
    require(
        pr["number"] == number
        and pr["state"] == "open"
        and pr["draft"] is False
        and pr["base"]["ref"] == "master"
        and pr["base"]["repo"]["id"] == repo_id
        and head["repo"]["id"] == repo_id
        and head["ref"].startswith("stitch/")
        and head["ref"] != "stitch/"
        and SHA.fullmatch(head["sha"])
        and pr["user"]["login"] == BOT
        and pr["user"]["type"] == "Bot",
        "PR is outside the Stitch scope",
    )
    require(pr["labels"] == [], "PR has labels")
    require(pr["auto_merge"] is None, "PR already has automatic merge enabled")
    states = {"clean"} if merge else {"clean", "behind"}
    require(pr["mergeable"] is True and pr["mergeable_state"] in states,
            "mergeability is unavailable or disallowed")
    return head["ref"], head["sha"]


def associated_pr(run, repo_id, number, branch, head, base):
    references = run["pull_requests"]
    require(len(references) == 1, "CI run lacks a unique PR association")
    pr = references[0]
    require(
        pr["number"] == number
        and pr["head"]["ref"] == branch
        and pr["head"]["sha"] == head
        and pr["head"]["repo"]["id"] == repo_id
        and pr["base"]["ref"] == "master"
        and pr["base"]["sha"] == base
        and pr["base"]["repo"]["id"] == repo_id,
        "CI run is associated with a different PR",
    )


def eligible_ci(runs, trigger, workflow_id, repo_id, number, branch, head, base):
    own_runs = [run for run in runs if run["head_repository"]["id"] == repo_id]
    require(own_runs and len({run["run_number"] for run in own_runs}) == len(own_runs),
            "latest CI run is unavailable or ambiguous")
    run = max(own_runs, key=lambda item: item["run_number"])
    require(
        run["id"] == trigger["id"]
        and run["run_attempt"] == trigger["run_attempt"]
        and run["workflow_id"] == trigger["workflow_id"] == workflow_id
        and run["path"].split("@", 1)[0] == CI_PATH
        and trigger["path"].split("@", 1)[0] == CI_PATH
        and run["repository"]["id"] == trigger["repository"]["id"] == repo_id
        and run["head_repository"]["id"] == trigger["head_repository"]["id"] == repo_id
        and run["head_branch"] == trigger["head_branch"] == branch
        and run["head_sha"] == trigger["head_sha"] == head
        and run["event"] == trigger["event"] == "pull_request"
        and run["status"] == trigger["status"] == "completed"
        and run["conclusion"] == trigger["conclusion"] == "success",
        "trigger is not the latest successful CI attempt for this head",
    )
    associated_pr(trigger, repo_id, number, branch, head, base)
    associated_pr(run, repo_id, number, branch, head, base)
    return run


def require_strict_checks(rules):
    # Only GitHub can enforce freshness atomically when another PR lands.
    for rule in rules:
        if rule["type"] == "required_status_checks":
            params = rule["parameters"]
            contexts = {check["context"] for check in params["required_status_checks"]}
            if params["strict_required_status_checks_policy"] is True and REQUIRED_JOBS <= contexts:
                return
    raise Ineligible("master needs a strict ruleset requiring both CI jobs")


def successful_jobs(jobs):
    for name in REQUIRED_JOBS:
        matches = [job for job in jobs if job["name"] == name]
        require(len(matches) == 1
                and matches[0]["status"] == "completed"
                and matches[0]["conclusion"] == "success", "required CI job did not succeed")


def open_pulls(github):
    pr_list = github.pages("pulls", state="open", base="master", sort="created")
    snapshot = {pr["number"]: (pr["base"]["sha"], pr["head"]["sha"]) for pr in pr_list}
    require(len(snapshot) == len(pr_list), "ambiguous open PR list")
    return snapshot


def check_overlap(github, number, paths, snapshot):
    own_paths = {path.casefold() for path in paths}
    for other in sorted(snapshot.keys() - {number}):
        files = github.pages(f"pulls/{other}/files", limit=3000)
        require(bool(files), "another open PR has an unavailable file list")
        other_paths = {file["filename"].casefold() for file in files}
        other_paths.update(file["previous_filename"].casefold() for file in files
                           if file["status"] in {"renamed", "copied"})
        require(own_paths.isdisjoint(other_paths), "another open PR touches an eligible path")


def check_direct_merge(github, number, base, head):
    owner, repo = github.repo.split("/")
    query = """
    query($owner: String!, $repo: String!, $number: Int!) {
      repository(owner: $owner, name: $repo) {
        mergeQueue(branch: "master") { id }
        pullRequest(number: $number) {
          baseRefOid
          headRefOid
          autoMergeRequest { enabledAt }
        }
      }
    }
    """
    result = json.loads(command("gh", "api", "graphql", "-f", f"query={query}",
                                "-f", f"owner={owner}", "-f", f"repo={repo}",
                                "-F", f"number={number}"))
    repository = result["data"]["repository"]
    pr = repository["pullRequest"]
    require(repository["mergeQueue"] is None and pr["autoMergeRequest"] is None,
            "PR uses a merge queue or already has automatic merge enabled")
    require((pr["baseRefOid"], pr["headRefOid"]) == (base, head), "PR revisions changed")


def merge(github, base):
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text(encoding="utf-8"))
    trigger = event["workflow_run"]
    references = trigger["pull_requests"]
    require(len(references) == 1, "CI event lacks a unique PR")
    number = references[0]["number"]
    endpoint = f"pulls/{number}"
    pr = github.api(endpoint)
    branch, head = stitch_head(pr, github.id, number, merge=True)
    require(pr["base"]["sha"] == base, "PR does not have the current base")
    associated_pr(trigger, github.id, number, branch, head, base)
    git("-c", "credential.helper=", "-c", "credential.helper=!gh auth git-credential",
        "fetch", "--no-tags", "--no-recurse-submodules", "--no-write-fetch-head", "origin", head)
    paths = allowed_paths(base, head)
    workflow = github.api("actions/workflows/ci.yml")
    require(workflow["path"] == CI_PATH and workflow["state"] == "active", "CI workflow unavailable")

    def check_reviews_and_ci():
        reviews = github.pages(f"{endpoint}/reviews")
        require(all(review["state"] in {"APPROVED", "COMMENTED", "DISMISSED"}
                    for review in reviews), "review requests changes or is ambiguous")
        run = eligible_ci(github.ci_runs(branch), trigger, workflow["id"],
                          github.id, number, branch, head, base)
        jobs = github.pages(f"actions/runs/{run['id']}/attempts/{run['run_attempt']}/jobs", key="jobs")
        successful_jobs(jobs)

    check_reviews_and_ci()
    snapshot = open_pulls(github)
    require(snapshot.get(number) == (base, head), "PR missing from current open PR list")
    check_overlap(github, number, paths, snapshot)

    # Re-read mutable decisions after file and overlap checks, then let GitHub
    # enforce its branch protections and the atomic head match.
    check_reviews_and_ci()
    check_direct_merge(github, number, base, head)
    require_strict_checks(github.pages("rules/branches/master"))
    require(open_pulls(github) == snapshot, "open PRs changed during overlap check")
    latest = github.api(endpoint)
    require(stitch_head(latest, github.id, number, merge=True) == (branch, head)
            and latest["base"]["sha"] == base and github.master() == base, "PR revisions changed")
    command("gh", "pr", "merge", str(number), "--repo", github.repo,
            "--squash", "--match-head-commit", head)
    print(f"Squash merge accepted for PR #{number}.")


def sync(github, base):
    number = int(os.environ["PR_NUMBER"])
    require(number > 0, "invalid PR number")
    endpoint = f"pulls/{number}"
    pr = github.api(endpoint)
    branch, head = stitch_head(pr, github.id, number, merge=False)
    comparison = github.api(f"compare/{base}...{head}")
    require(comparison["base_commit"]["sha"] == base and comparison["behind_by"] > 0,
            "Stitch branch is already up to date")
    require(all(run["head_sha"] != head or run["status"] == "completed"
                for run in github.ci_runs(branch)), "CI is still running for this head")
    latest = github.api(endpoint)
    require(stitch_head(latest, github.id, number, merge=False) == (branch, head)
            and latest["base"]["sha"] == base and github.master() == base, "PR revisions changed")
    github.api(f"{endpoint}/update-branch", "--method", "PUT", "-f", f"expected_head_sha={head}")
    print(f"Branch update accepted for PR #{number}.")


def main(action):
    github = GitHub(os.environ["GITHUB_REPOSITORY"])
    base = github.master()
    require(git("rev-parse", "HEAD").decode().strip() == base, "trusted checkout is stale")
    {"merge": merge, "sync": sync}[action](github, base)


if __name__ == "__main__":
    try:
        main(sys.argv[1])
    except Ineligible as error:
        print(f"Skipping Stitch PR: {error}.")
    except (KeyError, TypeError, ValueError, ET.ParseError, subprocess.CalledProcessError) as error:
        sys.exit(f"Stitch PR operation stopped: unavailable or invalid data ({type(error).__name__}).")
