import copy
import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

import stitch_pr_policy as policy


REPO_ID = 1
PR = 7
BRANCH = "stitch/example"
BASE = "a" * 40
HEAD = "b" * 40
WORKFLOW = 5
LOCALE = "app/src/main/res/values-ja/strings.xml"
TRANSLATION = '<resources>\n    <string name="label">以前の文言</string>\n</resources>\n'


def pull():
    return {
        "number": PR,
        "state": "open",
        "draft": False,
        "base": {"ref": "master", "repo": {"id": REPO_ID}, "sha": BASE},
        "head": {"ref": BRANCH, "repo": {"id": REPO_ID}, "sha": HEAD},
        "user": {"login": policy.BOT, "type": "Bot"},
        "labels": [],
        "auto_merge": None,
        "mergeable": True,
        "mergeable_state": "clean",
    }


def run():
    return {
        "id": 13,
        "run_number": 9,
        "run_attempt": 1,
        "workflow_id": WORKFLOW,
        "path": policy.CI_PATH,
        "repository": {"id": REPO_ID},
        "head_repository": {"id": REPO_ID},
        "head_branch": BRANCH,
        "head_sha": HEAD,
        "event": "pull_request",
        "status": "completed",
        "conclusion": "success",
        "pull_requests": [pull()],
    }


def strict_rules():
    return [{"type": "required_status_checks", "parameters": {
        "strict_required_status_checks_policy": True,
        "required_status_checks": [{"context": name} for name in policy.REQUIRED_JOBS],
    }}]


class ApiPolicyTests(unittest.TestCase):
    def test_sync_excludes_enabled_auto_merge(self):
        with self.assertRaises(policy.Ineligible):
            policy.stitch_head({**pull(), "auto_merge": {}}, REPO_ID, PR, merge=False)

    def test_sync_updates_only_the_unchanged_idle_branch(self):
        for failure in (None, "running", "current", "new_head", "new_base", "label"):
            with self.subTest(failure=failure), patch.dict(os.environ, {"PR_NUMBER": str(PR)}):
                github = Mock(id=REPO_ID)
                github.master.return_value = "c" * 40 if failure == "new_base" else BASE
                github.ci_runs.return_value = [
                    {**run(), "status": "in_progress" if failure == "running" else "completed"}
                ]
                latest = pull()
                if failure == "new_head":
                    latest["head"]["sha"] = "d" * 40
                if failure == "label":
                    latest["labels"] = [{"name": "hold"}]
                github.api.side_effect = [
                    {**pull(), "mergeable_state": "behind"},
                    {"base_commit": {"sha": BASE}, "behind_by": 0 if failure == "current" else 1},
                    latest,
                    {},
                ]
                if failure:
                    with self.assertRaises(policy.Ineligible):
                        policy.sync(github, BASE)
                    self.assertFalse(any("PUT" in call.args for call in github.api.call_args_list))
                else:
                    with patch("builtins.print"):
                        policy.sync(github, BASE)
                    github.api.assert_called_with(f"pulls/{PR}/update-branch", "--method", "PUT",
                                                  "-f", f"expected_head_sha={HEAD}")

    def test_requires_strict_ruleset_with_both_jobs(self):
        policy.require_strict_checks(strict_rules())
        relaxed = strict_rules()
        relaxed[0]["parameters"]["strict_required_status_checks_policy"] = False
        missing = strict_rules()
        missing[0]["parameters"]["required_status_checks"].pop()
        for rules in ([], [{"type": "deletion"}], relaxed, missing):
            with self.subTest(rules=rules), self.assertRaises(policy.Ineligible):
                policy.require_strict_checks(rules)

    def test_stale_base_in_either_ci_source(self):
        stale = run()
        stale["pull_requests"][0]["base"]["sha"] = "d" * 40
        for latest, event in ((stale, run()), (run(), stale)):
            with self.assertRaises(policy.Ineligible):
                policy.eligible_ci([latest], event, WORKFLOW, REPO_ID, PR, BRANCH, HEAD, BASE)

    def test_only_confirmed_same_repo_stitch_prs(self):
        self.assertEqual(policy.stitch_head(pull(), REPO_ID, PR, merge=True), (BRANCH, HEAD))
        for field, value in (
            ("user", {"login": "Yueby", "type": "User"}),
            ("user", {"login": "app/google-labs-stitch", "type": "Bot"}),
            ("draft", True),
            ("labels", [{"name": "do-not-merge"}]),
            ("auto_merge", {"merge_method": "squash"}),
            ("head", {**pull()["head"], "repo": {"id": 2}}),
            ("head", {**pull()["head"], "ref": "feature/other"}),
            ("mergeable", None),
            ("mergeable_state", "blocked"),
            ("mergeable_state", "behind"),
        ):
            with self.subTest(field=field, value=value), self.assertRaises(policy.Ineligible):
                policy.stitch_head({**pull(), field: value}, REPO_ID, PR, merge=True)

    def test_ci_requires_exact_run_and_attempt_with_both_successful_jobs(self):
        trigger = run()
        self.assertEqual(policy.eligible_ci([trigger], copy.deepcopy(trigger), WORKFLOW,
                                           REPO_ID, PR, BRANCH, HEAD, BASE), trigger)
        for change in (
            {"run_attempt": 2},
            {"workflow_id": 6},
            {"pull_requests": []},
            {"pull_requests": [pull(), pull()]},
            {"conclusion": "failure"},
            {"head_sha": "c" * 40},
        ):
            with self.subTest(change=change), self.assertRaises(policy.Ineligible):
                policy.eligible_ci([{**trigger, **change}], trigger, WORKFLOW,
                                   REPO_ID, PR, BRANCH, HEAD, BASE)
        newer = {**trigger, "id": 14, "run_number": 10, "status": "in_progress"}
        with self.assertRaises(policy.Ineligible):
            policy.eligible_ci([trigger, newer], trigger, WORKFLOW, REPO_ID, PR, BRANCH, HEAD, BASE)
        jobs = [{"name": name, "status": "completed", "conclusion": "success"}
                for name in sorted(policy.REQUIRED_JOBS)]
        policy.successful_jobs(jobs)
        for invalid in (jobs[1:], jobs + jobs, [{**jobs[0], "conclusion": "skipped"}, jobs[1]]):
            with self.assertRaises(policy.Ineligible):
                policy.successful_jobs(invalid)

    def test_pagination_and_rename_overlap(self):
        github = object.__new__(policy.GitHub)
        github.api = Mock(return_value=[
            {"total_count": 2, "jobs": [{"name": "first"}]},
            {"total_count": 2, "jobs": [{"name": "second"}]},
        ])
        self.assertEqual(len(github.pages("jobs", key="jobs")), 2)
        github.api.assert_called_once_with("jobs?per_page=100", "--paginate", "--slurp")
        github.api.return_value = [{"total_count": 2, "jobs": [{"name": "first"}]}]
        with self.assertRaises(policy.Ineligible):
            github.pages("jobs", key="jobs")
        github.api.return_value = [[{"filename": "other.md", "status": "modified"}],
                                   [{"filename": "new.md", "status": "renamed",
                                     "previous_filename": "readme.md"}]]
        with self.assertRaises(policy.Ineligible):
            policy.check_overlap(github, PR, {"README.md"}, {PR: (), PR + 1: ()})
        with self.assertRaises(policy.Ineligible):
            github.pages("files", limit=2)

    def test_locale_rejects_placeholders_markup_and_non_string_edits(self):
        for edited in (
            TRANSLATION.replace("以前の文言", "%1$s"),
            TRANSLATION.replace("以前の文言", "@string/other"),
            TRANSLATION.replace("以前の文言", '<b>変更</b>'),
            TRANSLATION.replace('name="label"', 'name="other"'),
            TRANSLATION.replace("</resources>", "<!-- sample -->\n</resources>"),
            TRANSLATION.replace("    <string", "    <!-- <string").replace("</string>", "</string> -->"),
        ):
            with self.subTest(edited=edited), self.assertRaises(policy.Ineligible):
                policy.plain_translation(TRANSLATION, edited)

    def test_merge_rechecks_mutable_policy_before_submitting(self):
        for failure in (None, "review", "base", "queue", "unprotected"):
            with self.subTest(failure=failure):
                github = Mock(id=REPO_ID, repo="owner/project")
                github.api.side_effect = lambda path: (
                    {"path": policy.CI_PATH, "state": "active", "id": WORKFLOW}
                    if path == "actions/workflows/ci.yml" else pull()
                )
                github.master.return_value = "c" * 40 if failure == "base" else BASE
                github.ci_runs.return_value = [run()]
                jobs = [{"name": name, "status": "completed", "conclusion": "success"}
                        for name in policy.REQUIRED_JOBS]
                reviews = iter([[], [{"state": "CHANGES_REQUESTED"}] if failure == "review" else []])
                pages = {
                    "rules/branches/master": lambda: [] if failure == "unprotected" else strict_rules(),
                    "pulls": lambda: [pull()],
                    f"pulls/{PR}/reviews": lambda: next(reviews),
                    "actions/runs/13/attempts/1/jobs": lambda: jobs,
                }
                github.pages.side_effect = lambda path, **kwargs: pages[path]()
                graph = {"data": {"repository": {
                    "mergeQueue": {"id": "queue"} if failure == "queue" else None,
                    "pullRequest": {"baseRefOid": BASE, "headRefOid": HEAD, "autoMergeRequest": None},
                }}}
                with (
                    patch.dict(os.environ, {"GITHUB_EVENT_PATH": "fixture.json"}),
                    patch.object(Path, "read_text", return_value=json.dumps({"workflow_run": run()})),
                    patch.object(policy, "git"),
                    patch.object(policy, "allowed_paths", return_value={"README.md"}),
                    patch.object(policy, "command", return_value=json.dumps(graph).encode()) as cli,
                    patch("builtins.print"),
                ):
                    if failure:
                        with self.assertRaises(policy.Ineligible):
                            policy.merge(github, BASE)
                        self.assertFalse(any(call.args[:3] == ("gh", "pr", "merge")
                                             for call in cli.call_args_list))
                    else:
                        policy.merge(github, BASE)
                        cli.assert_called_with("gh", "pr", "merge", str(PR), "--repo", github.repo,
                                               "--squash", "--match-head-commit", HEAD)


class GitPolicyTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        original_git = policy.git
        git_in_fixture = patch.object(
            policy, "git", side_effect=lambda *args: original_git("-C", directory.name, *args)
        )
        git_in_fixture.start()
        self.addCleanup(git_in_fixture.stop)
        policy.git("init", "-q")
        policy.git("config", "core.autocrlf", "false")
        policy.git("config", "commit.gpgsign", "false")
        self.write("README.md", "Before\n")
        self.write("docs/ex-implemented-issues.md", "Tracked issue\n")
        self.write("docs/stitch-loop.md", "Rules\n")
        self.write("docs/rust-server-migration/README.md", "Migration plan\n")
        self.write("AGENTS.md", "Instructions\n")
        self.write(LOCALE, TRANSLATION)
        self.base = self.commit()

    def write(self, name, text):
        target = self.root / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8", newline="\n")

    def commit(self):
        policy.git("add", "--all")
        policy.git("-c", "user.name=Offline Fixture", "-c", "user.email=fixture@example.com",
                   "commit", "-qm", "Fixture")
        return policy.git("rev-parse", "HEAD").decode().strip()

    def test_small_documentation_edit(self):
        self.write("README.md", "After\n")
        self.assertEqual(policy.allowed_paths(self.base, self.commit()), {"README.md"})

    def test_plain_locale_edit(self):
        self.write(LOCALE, TRANSLATION.replace("以前", "現在"))
        self.assertEqual(policy.allowed_paths(self.base, self.commit()), {LOCALE})

    def test_old_base(self):
        self.write("README.md", "Candidate\n")
        head = self.commit()
        policy.git("checkout", "--detach", self.base)
        self.write("AGENTS.md", "Unrelated master change\n")
        newest_base = self.commit()
        with self.assertRaisesRegex(policy.Ineligible, "lacks current master"):
            policy.allowed_paths(newest_base, head)

    def test_mixed_and_excluded_paths(self):
        for name in (LOCALE, "AGENTS.md", "docs/stitch-loop.md", "docs/ex-implemented-issues.md",
                     "docs/rust-server-migration/README.md", ".github/workflows/ci.yml",
                     "app/src/main/res/values/strings.xml"):
            with self.subTest(path=name):
                policy.git("checkout", "--detach", self.base)
                self.write("README.md", "Candidate\n")
                self.write(name, TRANSLATION.replace("以前", "現在") if name == LOCALE else "Changed\n")
                with self.assertRaises(policy.Ineligible):
                    policy.allowed_paths(self.base, self.commit())

    def test_mode_change(self):
        self.write("README.md", "Candidate\n")
        policy.git("add", "README.md")
        policy.git("update-index", "--chmod=+x", "README.md")
        policy.git("-c", "user.name=Offline Fixture", "-c", "user.email=fixture@example.com",
                   "commit", "-qm", "Fixture")
        head = policy.git("rev-parse", "HEAD").decode().strip()
        with self.assertRaises(policy.Ineligible):
            policy.allowed_paths(self.base, head)

    def test_rename_and_oversized_edit(self):
        os.rename(self.root / "README.md", self.root / "README_ZH_CN.md")
        with self.assertRaises(policy.Ineligible):
            policy.allowed_paths(self.base, self.commit())
        policy.git("checkout", "--detach", self.base)
        self.write("README.md", "New line\n" * policy.MAX_LINES)
        with self.assertRaisesRegex(policy.Ineligible, "line limit"):
            policy.allowed_paths(self.base, self.commit())


if __name__ == "__main__":
    unittest.main()
