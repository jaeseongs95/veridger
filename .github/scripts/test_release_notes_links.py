# SPDX-License-Identifier: AGPL-3.0-or-later

import contextlib
import inspect
import io
import re
import runpy
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch
from urllib.parse import urlsplit

import release_notes_links as links
from ledger_cases import veridger_case, veridger_kind


REPOSITORY_ROOT = Path(__file__).resolve().parents[2]
FOLDER = "docs/release-notes"
TAG = "v11.0.2"
BASE = f"https://github.com/jaeseongs95/veridger/blob/{TAG}"


def fixed(text, folder=FOLDER, tag=TAG, repository=links.DEFAULT_REPOSITORY):
    return links.rewrite(text, folder, tag, repository)


@veridger_kind("UNIT")
class AbsoluteLinkTest(unittest.TestCase):
    """a relative path of the note becomes a link to the same file at the tag."""

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8192")
    def test_the_links_of_the_published_notes(self):
        self.assertEqual(links.absolute_link("../mcp.md#attachments", FOLDER, TAG, links.DEFAULT_REPOSITORY),
                         f"{BASE}/docs/mcp.md#attachments")
        self.assertEqual(links.absolute_link("../mcp.ko.md#첨부", FOLDER, TAG, links.DEFAULT_REPOSITORY),
                         f"{BASE}/docs/mcp.ko.md#첨부")
        self.assertEqual(links.absolute_link("../installation.md#verifying-a-release", FOLDER, TAG,
                                             links.DEFAULT_REPOSITORY),
                         f"{BASE}/docs/installation.md#verifying-a-release")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8193")
    def test_other_forms_of_a_path(self):
        def absolute(target):
            return links.absolute_link(target, FOLDER, TAG, "owner/name")

        self.assertEqual(absolute("10.0.0.md"), f"https://github.com/owner/name/blob/{TAG}/docs/release-notes/10.0.0.md")
        self.assertEqual(absolute("./10.0.0.md"), f"https://github.com/owner/name/blob/{TAG}/docs/release-notes/10.0.0.md")
        self.assertEqual(absolute("../../README.md"), f"https://github.com/owner/name/blob/{TAG}/README.md")
        self.assertEqual(absolute("/docs/mcp.md"), f"https://github.com/owner/name/blob/{TAG}/docs/mcp.md")
        self.assertEqual(absolute("../a b.md"), f"https://github.com/owner/name/blob/{TAG}/docs/a%20b.md")
        self.assertEqual(absolute("../mcp.md?plain=1#x"), f"https://github.com/owner/name/blob/{TAG}/docs/mcp.md?plain=1#x")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8194")
    def test_a_folder_goes_to_tree(self):
        def absolute(target):
            return links.absolute_link(target, FOLDER, TAG, "owner/name")

        self.assertEqual(absolute("./"), f"https://github.com/owner/name/tree/{TAG}/docs/release-notes/")
        self.assertEqual(absolute("../"), f"https://github.com/owner/name/tree/{TAG}/docs/")
        self.assertEqual(absolute("../../"), f"https://github.com/owner/name/tree/{TAG}/")
        self.assertEqual(absolute("/"), f"https://github.com/owner/name/tree/{TAG}/")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8195")
    def test_what_is_not_a_path_of_the_repository_stays(self):
        addresses = [f"{scheme}://example.com/a.md" for scheme in ("https", "http", "ftp")]
        for target in (*addresses, "", "#heading", "mailto:a@example.com", "//example.com/a.md", "?only=query"):
            with self.subTest(target=target):
                self.assertEqual(links.absolute_link(target, FOLDER, TAG, "owner/name"), target)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8196")
    def test_a_path_out_of_the_repository_is_an_error(self):
        for target in ("../../../outside.md", "../../..", "../../../"):
            with self.subTest(target=target), self.assertRaisesRegex(links.LinkError, "leaves the repository"):
                links.absolute_link(target, FOLDER, TAG, "owner/name")


@veridger_kind("UNIT")
class RewriteTest(unittest.TestCase):
    """the links of a note in all their forms, and the text that is not a link."""

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8197")
    def test_inline_links_images_and_titles(self):
        text = ("See [Verifying](../installation.md#verifying-a-release) and ![shot](../screenshots/a.png \"A shot\").\n"
                "Two on a line: [a](../a.md) and [b](../b.md).\n")
        self.assertEqual(fixed(text), (f"See [Verifying]({BASE}/docs/installation.md#verifying-a-release) and "
                                       f"![shot]({BASE}/docs/screenshots/a.png \"A shot\").\n"
                                       f"Two on a line: [a]({BASE}/docs/a.md) and [b]({BASE}/docs/b.md).\n"))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8198")
    def test_angle_brackets_reference_definitions_and_html(self):
        text = ("[a](<../a b.md>)\n"
                "[ref][1]\n"
                "[1]: ../mcp.md \"MCP\"\n"
                "  [2]: <../x y.md>\n"
                "<a href=\"../mcp.md\">mcp</a> <img src='../screenshots/a.png'>\n")
        self.assertEqual(fixed(text), (f"[a](<{BASE}/docs/a%20b.md>)\n"
                                       "[ref][1]\n"
                                       f"[1]: {BASE}/docs/mcp.md \"MCP\"\n"
                                       f"  [2]: <{BASE}/docs/x%20y.md>\n"
                                       f"<a href=\"{BASE}/docs/mcp.md\">mcp</a> <img src='{BASE}/docs/screenshots/a.png'>\n"))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8199")
    def test_links_that_need_no_change_stay(self):
        text = ("[web](https://example.com/a.md) [mail](mailto:a@example.com) [here](#new) <https://example.com/x>\n"
                "plain text with (parentheses) and [brackets] only\n")
        self.assertEqual(fixed(text), text)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8200")
    def test_code_is_not_changed(self):
        text = ("Run `[x](../a.md)` as it is and [y](../b.md).\n"
                "``a ` [z](../c.md)``\n"
                "```\n"
                "[in a fence](../d.md)\n"
                "```\n"
                "~~~~text\n"
                "[in a tilde fence](../e.md)\n"
                "~~~\n"
                "[still inside](../f.md)\n"
                "~~~~\n"
                "[after](../g.md)\n")
        self.assertEqual(fixed(text), ("Run `[x](../a.md)` as it is and "
                                       f"[y]({BASE}/docs/b.md).\n"
                                       "``a ` [z](../c.md)``\n"
                                       "```\n"
                                       "[in a fence](../d.md)\n"
                                       "```\n"
                                       "~~~~text\n"
                                       "[in a tilde fence](../e.md)\n"
                                       "~~~\n"
                                       "[still inside](../f.md)\n"
                                       "~~~~\n"
                                       f"[after]({BASE}/docs/g.md)\n"))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8201")
    def test_a_fence_of_another_kind_does_not_close_a_fence(self):
        text = "```\n~~~\n[a](../a.md)\n```\n[b](../b.md)\n"
        self.assertEqual(fixed(text), f"```\n~~~\n[a](../a.md)\n```\n[b]({BASE}/docs/b.md)\n")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8202")
    def test_line_endings_and_a_missing_last_newline_are_kept(self):
        self.assertEqual(fixed("[a](../a.md)\r\n[b](../b.md)"), f"[a]({BASE}/docs/a.md)\r\n[b]({BASE}/docs/b.md)")
        self.assertEqual(fixed(""), "")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8203")
    def test_the_second_run_changes_nothing(self):
        once = fixed("[a](../a.md#x) ![i](../i.png)\n[1]: ../r.md\n")
        self.assertEqual(fixed(once), once)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8204")
    def test_the_borders_of_the_link_patterns(self):
        # the target runs to the first blank or to the parenthesis that closes the link; what follows it up to the closing parenthesis is the tail
        self.assertEqual(fixed("[a](../a.md \"t (x\")"), f"[a]({BASE}/docs/a.md \"t (x\")")
        self.assertEqual(fixed("[a](  ../a.md  )"), f"[a](  {BASE}/docs/a.md  )")
        self.assertEqual(fixed("[a](../a.md<b)"), f"[a]({BASE}/docs/a.md<b)")
        self.assertEqual(fixed("[a](<../a.md>x)"), f"[a](<{BASE}/docs/a.md>x)")
        self.assertEqual(fixed("[a](<../a b.md> \"t\")"), f"[a](<{BASE}/docs/a%20b.md> \"t\")")
        # no closing parenthesis on the line, an angle target that is not closed, or an empty target: nothing to fix
        for text in ("[a](../a.md", "[a](<../a.md", "[a]()", "[a](   )", "[a](../a.md\n)"):
            self.assertEqual(fixed(text), text, text)
        self.assertEqual(fixed("[a](../a.md\n[b](../b.md)"), f"[a](../a.md\n[b]({BASE}/docs/b.md)")
        # a reference definition: any number of blanks, a closed angle target, a title; four blanks make it code; no target no link
        self.assertEqual(fixed("[1]:    ../a.md"), f"[1]:    {BASE}/docs/a.md")
        self.assertEqual(fixed("[1]: <../a b.md> \"t\""), f"[1]: <{BASE}/docs/a%20b.md> \"t\"")
        self.assertEqual(fixed("[1]: ../a.md \"t\" more"), f"[1]: {BASE}/docs/a.md \"t\" more")
        for text in ("    [1]: ../a.md", "[1]:", "[1]:   ", "[]: ../a.md"):
            self.assertEqual(fixed(text), text, text)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8205")
    def test_parentheses_in_pairs_belong_to_the_target(self):
        self.assertEqual(fixed("[guide](../a(1).md) and [b](../b.md)"),
                         f"[guide]({BASE}/docs/a%281%29.md) and [b]({BASE}/docs/b.md)")
        self.assertEqual(fixed("([a](../a((x)y).md#z))"), f"([a]({BASE}/docs/a%28%28x%29y%29.md#z))")
        # a parenthesis without its partner leaves the link open, so it is no link
        self.assertEqual(fixed("[a](../a(1.md)"), "[a](../a(1.md)")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8206")
    def test_long_lines_with_no_closing_parenthesis_are_read_in_one_pass(self):
        run = "x" * 200_000
        # CPU time of this process, so that other work on the machine does not count
        started = time.process_time()
        for text in ("[a](" + run, "[a](" + run + " " + run, "![a](<" + run + " " + run, "[a](" + run + "\n"):
            self.assertEqual(fixed(text), text)
        folder = f"{BASE}/docs/release-notes/"
        self.assertEqual(fixed("[1]: " + run), f"[1]: {folder}{run}")
        self.assertEqual(fixed("[1]: " + run + " " + run), f"[1]: {folder}{run} {run}")
        self.assertEqual(fixed("[1]: " + run + "\n"), f"[1]: {folder}{run}\n")
        self.assertLess(time.process_time() - started, 20.0)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8207")
    def test_a_folder_of_another_depth(self):
        self.assertEqual(fixed("[a](b.md)", folder="docs/"), f"[a]({BASE}/docs/b.md)")
        self.assertEqual(fixed("[a](b.md)", folder="."), f"[a]({BASE}/b.md)")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8208")
    def test_a_link_out_of_the_repository_stops_the_run(self):
        with self.assertRaises(links.LinkError):
            fixed("fine [a](../a.md) and bad [b](../../../b.md)\n")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8209")
    def test_the_tag_and_the_repository_are_checked(self):
        for tag in ("11.0.2", "v11.0", "v11.0.2-rc1", "main", "", "v11.0.2/../x"):
            with self.subTest(tag=tag), self.assertRaisesRegex(ValueError, "tag must look like"):
                fixed("[a](../a.md)", tag=tag)
        for repository in ("", "owner", "a/b/c", "owner/na me", "owner/name)"):
            with self.subTest(repository=repository), self.assertRaisesRegex(ValueError, "owner/name"):
                fixed("[a](../a.md)", repository=repository)


@veridger_kind("UNIT")
class PublishedNotesTest(unittest.TestCase):
    """the release notes of the repository, with the links of the files that exist."""

    LINK = re.compile(r"]\((?P<target>https://github\.com/jaeseongs95/veridger/blob/v\d+\.\d+\.\d+/(?P<path>[^)#\s]+))")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8210")
    def test_every_note_comes_out_without_a_relative_link_to_a_file_that_exists(self):
        notes = sorted((REPOSITORY_ROOT / FOLDER).glob("*.md"))
        self.assertGreater(len(notes), 10)
        converted = 0
        for note in notes:
            with self.subTest(note=note.name):
                text = note.read_text(encoding="utf-8")
                out = fixed(text, tag="v" + note.stem)
                for match in self.LINK.finditer(out):
                    converted += 1
                    rel = match.group("path")
                    exists = (REPOSITORY_ROOT / rel).exists()
                    if not exists and ("v" + note.stem) in PUBLISHED_AT:
                        probe = subprocess.run(
                            ["git", "cat-file", "-e", f"v{note.stem}:{rel}"],
                            cwd=REPOSITORY_ROOT,
                            check=False,
                            capture_output=True,
                        )
                        exists = probe.returncode == 0
                    self.assertTrue(exists, match.group("target"))
                # What is left after the fix is an absolute URL (it has a scheme) or a fragment, never a relative path.
                remaining = [m for m in re.finditer(r"]\(([^)\s]+)", out)
                             if not urlsplit(m.group(1)).scheme and not m.group(1).startswith("#")]
                self.assertEqual([], [m.group(1) for m in remaining])
                self.assertEqual(fixed(out, tag="v" + note.stem), out)
        self.assertGreater(converted, 5)


# the time of publication of every published release, as gh release view <tag> --json publishedAt reports it; a published
# release keeps its time, so the dates of these notes are fixed
PUBLISHED_AT = {
    "v1.0.0": "2026-11-07T15:34:41Z",
    "v1.1.0": "2026-11-08T10:54:50Z",
    "v2.0.0": "2026-11-25T09:55:38Z",
    "v2.0.1": "2026-11-25T11:20:23Z",
    "v2.0.2": "2026-11-25T13:39:16Z",
    "v2.1.0": "2026-11-26T01:14:50Z",
    "v2.1.1": "2026-11-26T03:10:28Z",
    "v3.0.0": "2026-11-26T05:31:39Z",
    "v4.0.0": "2026-11-26T09:59:29Z",
    "v4.0.1": "2026-11-26T10:52:48Z",
    "v4.1.0": "2026-11-26T13:57:43Z",
    "v4.2.0": "2026-11-26T18:33:14Z",
    "v4.3.0": "2026-11-26T23:06:03Z",
    "v4.3.1": "2026-11-27T10:40:54Z",
    "v4.3.2": "2026-11-27T13:00:39Z",
    "v4.4.0": "2026-11-27T14:59:23Z",
    "v4.4.1": "2026-11-27T16:15:19Z",
    "v5.0.0": "2026-11-28T05:09:44Z",
    "v6.0.0": "2026-11-28T07:34:28Z",
    "v7.0.0": "2026-11-28T10:14:59Z",
    "v8.0.0": "2026-11-28T20:10:31Z",
    "v8.1.0": "2026-11-29T03:31:05Z",
    "v9.0.0": "2026-11-29T07:04:06Z",
    "v9.0.1": "2026-11-29T07:19:16Z",
    "v9.0.2": "2026-11-29T07:25:59Z",
    "v10.0.0": "2026-11-29T11:18:12Z",
    "v10.0.1": "2026-11-29T11:59:21Z",
    "v10.0.2": "2026-11-29T12:47:07Z",
    "v10.0.3": "2026-11-29T14:12:59Z",
    "v11.0.0": "2026-11-30T06:11:55Z",
    "v11.0.1": "2026-11-30T06:50:44Z",
    "v11.0.2": "2026-11-30T08:10:05Z",
    "v12.0.0": "2026-12-01T06:15:09Z",
    "v12.1.0": "2026-12-01T12:52:26Z",
    "v12.2.0": "2026-12-02T00:47:39Z",
    "v12.3.0": "2026-12-02T03:37:27Z",
    "v12.3.1": "2026-12-02T06:51:59Z",
    "v12.4.0": "2026-12-02T10:19:29Z",
    "v12.4.1": "2026-12-02T15:16:12Z",
    "v12.4.2": "2026-12-03T05:50:15Z",
    "v13.0.0": "2026-12-03T14:31:54Z",
    "v13.1.0": "2026-12-04T05:45:57Z",
    "v13.1.1": "2026-12-04T09:25:36Z",
    "v14.0.0": "2026-12-04T13:36:21Z",
    "v14.0.1": "2026-12-04T19:26:07Z",
    "v14.1.0": "2026-12-06T05:06:33Z",
    "v14.2.0": "2026-12-06T15:27:41Z",
    "v14.2.1": "2026-12-07T15:21:28Z",
    "v14.2.2": "2026-12-07T17:26:17Z",
    "v15.0.0": "2026-12-07T20:45:21Z",
    "v15.0.1": "2026-12-08T19:33:39Z",
    "v15.0.2": "2026-12-09T02:49:01Z",
    "v15.0.3": "2026-12-09T10:11:13Z",
    "v15.0.4": "2026-12-13T01:33:31Z",
    "v16.0.0": "2026-12-14T18:34:10Z",
    "v16.1.0": "2026-12-16T02:22:49Z",
    "v17.0.0": "2026-12-17T02:30:00Z",
    "v17.0.1": "2026-12-17T04:51:57Z",
    "v17.0.2": "2026-12-17T09:55:03Z",
    "v18.0.0": "2026-12-23T19:48:34Z",
    "v18.1.0": "2026-12-26T10:01:56Z",
    "v18.1.1": "2026-12-27T00:59:21Z",
    "v18.2.0": "2026-12-29T01:58:13Z",
    "v18.3.0": "2026-12-30T14:36:10Z",
    "v18.3.1": "2026-12-31T06:12:29Z",
    "v18.4.0": "2027-01-01T07:56:59Z",
    "v18.4.1": "2027-01-01T15:42:32Z",
    "v18.4.2": "2027-01-02T02:01:19Z",
    "v18.4.3": "2027-01-02T02:49:09Z",
}


@veridger_kind("UNIT")
class PublishedDateTest(unittest.TestCase):
    """The date of the title of a note is the UTC date on which its release was published."""

    NOTE = "# veridger 14.0.1 (2026-12-04)\n\nSchema-Version: V33\n"

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8211")
    def test_the_utc_date_of_the_time_of_publication_is_the_date_of_the_title(self):
        for published_at in ("2026-12-04T19:26:07Z", "2026-12-04T00:00:00Z", "2026-12-04T23:59:59z",
                             "2026-12-05T04:26:07+09:00", "2026-12-03T20:00:00-05:00", " 2026-12-04T19:26:07+00:00\n"):
            with self.subTest(published_at=published_at):
                links.check_published_date(self.NOTE, published_at)
        links.check_published_date(self.NOTE.replace("\n", "\r\n"), "2026-12-04T19:26:07Z")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8212")
    def test_a_title_with_another_date_is_an_error(self):
        for published_at, published in (("2026-12-05T00:00:00Z", "2026-12-05"), ("2026-12-03T23:59:59Z", "2026-12-03"),
                                        ("2026-12-04T08:59:59+09:00", "2026-12-03"),
                                        ("2026-12-04T19:00:00-05:00", "2026-12-05")):
            with self.subTest(published_at=published_at), self.assertRaises(ValueError) as failure:
                links.check_published_date(self.NOTE, published_at)
            self.assertEqual(str(failure.exception), "the title of the note has the date 2026-12-04, but the release was "
                                                     f"published on {published} (UTC)")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8213")
    def test_a_time_without_a_zone_or_that_is_no_time_is_an_error(self):
        for published_at, message in (("2026-12-04T19:26:07", "must name its zone"), ("2026-12-04", "must name its zone"),
                                      ("yesterday", "must be an ISO 8601 time"), ("", "must be an ISO 8601 time"),
                                      ("2026-12-32T00:00:00Z", "must be an ISO 8601 time")):
            with self.subTest(published_at=published_at), self.assertRaises(ValueError) as failure:
                links.check_published_date(self.NOTE, published_at)
            self.assertIn(message, str(failure.exception))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8214")
    def test_a_note_without_a_dated_title_is_an_error(self):
        for note in ("# veridger 14.0.1\n", "veridger 14.0.1 (2026-12-04)\n", "\n# veridger 14.0.1 (2026-12-04)\n",
                     "# veridger 14.0.1 (2026-12-4)\n", "# veridger 14.0.1 (2026-12-04) draft\n", ""):
            with self.subTest(note=note), self.assertRaises(ValueError) as failure:
                links.check_published_date(note, "2026-12-04T19:26:07Z")
            self.assertIn("not a title", str(failure.exception))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8215")
    def test_every_published_note_has_the_utc_date_of_its_release(self):
        notes = REPOSITORY_ROOT / FOLDER
        properties = (REPOSITORY_ROOT / "gradle.properties").read_text(encoding="utf-8")
        # the version of the build may not be published yet; every other note is that of a published release
        current = re.search(r"^version=(\S+)$", properties, re.MULTILINE).group(1)
        listed = {tag[1:] for tag in PUBLISHED_AT}
        self.assertEqual(set(), {note.stem for note in notes.glob("*.md")} - listed - {current})
        for tag, published_at in PUBLISHED_AT.items():
            with self.subTest(tag=tag):
                links.check_published_date((notes / f"{tag[1:]}.md").read_text(encoding="utf-8"), published_at)


@veridger_kind("UNIT")
class CommandLineTest(unittest.TestCase):
    """the command line: standard output, a file, and the failures."""

    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.notes = self.root / "docs" / "release-notes"
        self.notes.mkdir(parents=True)
        self.note = self.notes / "11.0.2.md"
        self.note.write_text("# veridger 11.0.2\n\nSee [guide](../guide.md#start) 설명.\n", encoding="utf-8", newline="\n")
        self.expected = f"# veridger 11.0.2\n\nSee [guide]({BASE}/docs/guide.md#start) 설명.\n"

    def run_main(self, *argv):
        stdout = io.TextIOWrapper(io.BytesIO(), encoding="ascii")
        stderr = io.StringIO()
        with patch.object(sys, "stdout", stdout), contextlib.redirect_stderr(stderr):
            status = links.main([str(self.note), *argv])
        stdout.flush()
        return status, stdout.buffer.getvalue(), stderr.getvalue()

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8216")
    def test_standard_output_gets_the_text_in_utf8_with_the_line_ends_of_the_note(self):
        status, out, err = self.run_main(TAG, "--root", str(self.root))
        self.assertEqual((status, err), (0, ""))
        self.assertEqual(out, self.expected.encode("utf-8"))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8217")
    def test_a_file_gets_the_text_and_its_folder_is_made(self):
        target = self.root / "out" / "notes.md"
        status, out, err = self.run_main(TAG, "--root", str(self.root), "-o", str(target), "--repo", "jaeseongs95/veridger")
        self.assertEqual((status, out, err), (0, b"", ""))
        self.assertEqual(target.read_bytes(), self.expected.encode("utf-8"))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8218")
    def test_the_repository_is_chosen_by_the_option(self):
        status, out, _ = self.run_main(TAG, "--root", str(self.root), "--repo", "owner/name")
        self.assertEqual(status, 0)
        self.assertIn(b"https://github.com/owner/name/blob/v11.0.2/docs/guide.md#start", out)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8219")
    def test_failures_give_status_1_and_a_message(self):
        for argv, message in (((TAG, "--root", str(self.root / "elsewhere")), "release_notes_links:"),
                              (("11.0.2", "--root", str(self.root)), "tag must look like"),
                              ((TAG, "--root", str(self.root), "--repo", "x"), "owner/name")):
            with self.subTest(argv=argv):
                status, out, err = self.run_main(*argv)
                self.assertEqual((status, out), (1, b""))
                self.assertIn("release_notes_links:", err)
                self.assertIn(message, err)
        self.note.write_text("[x](../../../x.md)\n", encoding="utf-8")
        status, _, err = self.run_main(TAG, "--root", str(self.root))
        self.assertEqual(status, 1)
        self.assertIn("leaves the repository", err)
        self.note.unlink()
        status, _, err = self.run_main(TAG, "--root", str(self.root))
        self.assertEqual(status, 1)
        self.assertIn("release_notes_links:", err)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8220")
    def test_the_date_of_the_note_is_checked_against_the_time_of_publication(self):
        """A note with another date than the time of publication gives no text."""
        self.note.write_text("# veridger 11.0.2 (2026-11-30)\n\nSee [guide](../guide.md#start).\n", encoding="utf-8",
                             newline="\n")
        target = self.root / "out" / "notes.md"
        status, out, err = self.run_main(TAG, "--root", str(self.root), "--published-at", "2026-12-01T00:10:05Z",
                                         "-o", str(target))
        self.assertEqual((status, out), (1, b""))
        self.assertIn("release_notes_links: the title of the note has the date 2026-11-30, but the release was published on "
                      "2026-12-01 (UTC)", err)
        self.assertFalse(target.exists())
        status, out, err = self.run_main(TAG, "--root", str(self.root), "--published-at", "2026-11-30T08:10:05Z",
                                         "-o", str(target))
        self.assertEqual((status, out, err), (0, b"", ""))
        self.assertEqual(target.read_text(encoding="utf-8"),
                         f"# veridger 11.0.2 (2026-11-30)\n\nSee [guide]({BASE}/docs/guide.md#start).\n")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8221")
    def test_the_script_runs_as_a_program(self):
        script = Path(inspect.getfile(links))
        stdout = io.TextIOWrapper(io.BytesIO(), encoding="ascii")
        with patch.object(sys, "argv", [str(script), str(self.note), TAG, "--root", str(self.root)]), \
                patch.object(sys, "stdout", stdout), self.assertRaises(SystemExit) as stop:
            runpy.run_path(str(script), run_name="__main__")
        self.assertEqual(stop.exception.code, 0)
        stdout.flush()
        self.assertEqual(stdout.buffer.getvalue(), self.expected.encode("utf-8"))


if __name__ == "__main__":
    unittest.main()
