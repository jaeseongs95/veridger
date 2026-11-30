# SPDX-License-Identifier: AGPL-3.0-or-later

import contextlib
import io
import re
import runpy
import sys
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch

import release_notes_links as links


REPOSITORY_ROOT = Path(__file__).resolve().parents[2]
FOLDER = "docs/release-notes"
TAG = "v11.0.2"
BASE = f"https://github.com/jaeseongs95/veridger/blob/{TAG}"


def fixed(text, folder=FOLDER, tag=TAG, repository=links.DEFAULT_REPOSITORY):
    return links.rewrite(text, folder, tag, repository)


class AbsoluteLinkTest(unittest.TestCase):
    """I0114-01: a relative path of the note becomes a link to the same file at the tag."""

    def test_the_links_of_the_published_notes(self):
        self.assertEqual(links.absolute_link("../mcp.md#attachments", FOLDER, TAG, links.DEFAULT_REPOSITORY),
                         f"{BASE}/docs/mcp.md#attachments")
        self.assertEqual(links.absolute_link("../mcp.ko.md#첨부", FOLDER, TAG, links.DEFAULT_REPOSITORY),
                         f"{BASE}/docs/mcp.ko.md#첨부")
        self.assertEqual(links.absolute_link("../installation.md#verifying-a-release", FOLDER, TAG,
                                             links.DEFAULT_REPOSITORY),
                         f"{BASE}/docs/installation.md#verifying-a-release")

    def test_other_forms_of_a_path(self):
        def absolute(target):
            return links.absolute_link(target, FOLDER, TAG, "owner/name")

        self.assertEqual(absolute("10.0.0.md"), f"https://github.com/owner/name/blob/{TAG}/docs/release-notes/10.0.0.md")
        self.assertEqual(absolute("./10.0.0.md"), f"https://github.com/owner/name/blob/{TAG}/docs/release-notes/10.0.0.md")
        self.assertEqual(absolute("../../README.md"), f"https://github.com/owner/name/blob/{TAG}/README.md")
        self.assertEqual(absolute("/docs/mcp.md"), f"https://github.com/owner/name/blob/{TAG}/docs/mcp.md")
        self.assertEqual(absolute("../a b.md"), f"https://github.com/owner/name/blob/{TAG}/docs/a%20b.md")
        self.assertEqual(absolute("../mcp.md?plain=1#x"), f"https://github.com/owner/name/blob/{TAG}/docs/mcp.md?plain=1#x")

    def test_a_folder_goes_to_tree(self):
        def absolute(target):
            return links.absolute_link(target, FOLDER, TAG, "owner/name")

        self.assertEqual(absolute("./"), f"https://github.com/owner/name/tree/{TAG}/docs/release-notes/")
        self.assertEqual(absolute("../"), f"https://github.com/owner/name/tree/{TAG}/docs/")
        self.assertEqual(absolute("../../"), f"https://github.com/owner/name/tree/{TAG}/")
        self.assertEqual(absolute("/"), f"https://github.com/owner/name/tree/{TAG}/")

    def test_what_is_not_a_path_of_the_repository_stays(self):
        for target in ("", "#heading", "https://example.com/a.md", "http://example.com", "mailto:a@example.com",
                       "//example.com/a.md", "ftp://example.com/x", "?only=query"):
            with self.subTest(target=target):
                self.assertEqual(links.absolute_link(target, FOLDER, TAG, "owner/name"), target)

    def test_a_path_out_of_the_repository_is_an_error(self):
        for target in ("../../../outside.md", "../../..", "../../../"):
            with self.subTest(target=target), self.assertRaisesRegex(links.LinkError, "leaves the repository"):
                links.absolute_link(target, FOLDER, TAG, "owner/name")


class RewriteTest(unittest.TestCase):
    """I0114-02: the links of a note in all their forms, and the text that is not a link."""

    def test_inline_links_images_and_titles(self):
        text = ("See [Verifying](../installation.md#verifying-a-release) and ![shot](../screenshots/a.png \"A shot\").\n"
                "Two on a line: [a](../a.md) and [b](../b.md).\n")
        self.assertEqual(fixed(text), (f"See [Verifying]({BASE}/docs/installation.md#verifying-a-release) and "
                                       f"![shot]({BASE}/docs/screenshots/a.png \"A shot\").\n"
                                       f"Two on a line: [a]({BASE}/docs/a.md) and [b]({BASE}/docs/b.md).\n"))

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

    def test_links_that_need_no_change_stay(self):
        text = ("[web](https://example.com/a.md) [mail](mailto:a@example.com) [here](#new) <https://example.com/x>\n"
                "plain text with (parentheses) and [brackets] only\n")
        self.assertEqual(fixed(text), text)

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

    def test_a_fence_of_another_kind_does_not_close_a_fence(self):
        text = "```\n~~~\n[a](../a.md)\n```\n[b](../b.md)\n"
        self.assertEqual(fixed(text), f"```\n~~~\n[a](../a.md)\n```\n[b]({BASE}/docs/b.md)\n")

    def test_line_endings_and_a_missing_last_newline_are_kept(self):
        self.assertEqual(fixed("[a](../a.md)\r\n[b](../b.md)"), f"[a]({BASE}/docs/a.md)\r\n[b]({BASE}/docs/b.md)")
        self.assertEqual(fixed(""), "")

    def test_the_second_run_changes_nothing(self):
        once = fixed("[a](../a.md#x) ![i](../i.png)\n[1]: ../r.md\n")
        self.assertEqual(fixed(once), once)

    def test_the_borders_of_the_link_patterns(self):
        # the target runs to the first blank or parenthesis; what follows it up to the closing parenthesis is the tail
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

    def test_long_lines_with_no_closing_parenthesis_are_read_in_one_pass(self):
        run = "x" * 200_000
        started = time.perf_counter()
        for text in ("[a](" + run, "[a](" + run + " " + run, "![a](<" + run + " " + run, "[a](" + run + "\n"):
            self.assertEqual(fixed(text), text)
        folder = f"{BASE}/docs/release-notes/"
        self.assertEqual(fixed("[1]: " + run), f"[1]: {folder}{run}")
        self.assertEqual(fixed("[1]: " + run + " " + run), f"[1]: {folder}{run} {run}")
        self.assertEqual(fixed("[1]: " + run + "\n"), f"[1]: {folder}{run}\n")
        self.assertLess(time.perf_counter() - started, 20.0)

    def test_a_folder_of_another_depth(self):
        self.assertEqual(fixed("[a](b.md)", folder="docs/"), f"[a]({BASE}/docs/b.md)")
        self.assertEqual(fixed("[a](b.md)", folder="."), f"[a]({BASE}/b.md)")

    def test_a_link_out_of_the_repository_stops_the_run(self):
        with self.assertRaises(links.LinkError):
            fixed("fine [a](../a.md) and bad [b](../../../b.md)\n")

    def test_the_tag_and_the_repository_are_checked(self):
        for tag in ("11.0.2", "v11.0", "v11.0.2-rc1", "main", "", "v11.0.2/../x"):
            with self.subTest(tag=tag), self.assertRaisesRegex(ValueError, "tag must look like"):
                fixed("[a](../a.md)", tag=tag)
        for repository in ("", "owner", "a/b/c", "owner/na me", "owner/name)"):
            with self.subTest(repository=repository), self.assertRaisesRegex(ValueError, "owner/name"):
                fixed("[a](../a.md)", repository=repository)


class PublishedNotesTest(unittest.TestCase):
    """I0114-03: the release notes of the repository, with the links of the files that exist."""

    LINK = re.compile(r"\]\((?P<target>https://github\.com/jaeseongs95/veridger/blob/v\d+\.\d+\.\d+/(?P<path>[^)#\s]+))")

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
                    self.assertTrue((REPOSITORY_ROOT / match.group("path")).exists(), match.group("target"))
                remaining = [m for m in re.finditer(r"\]\(([^)\s]+)", out)
                             if not m.group(1).startswith(("http://", "https://", "#", "mailto:"))]
                self.assertEqual([], [m.group(1) for m in remaining])
                self.assertEqual(fixed(out, tag="v" + note.stem), out)
        self.assertGreater(converted, 5)

    def test_the_link_of_the_10_0_0_note(self):
        out = fixed((REPOSITORY_ROOT / FOLDER / "10.0.0.md").read_text(encoding="utf-8"), tag="v10.0.0")
        self.assertIn("(https://github.com/jaeseongs95/veridger/blob/v10.0.0/docs/mcp.md#attachments)", out)
        self.assertIn("(https://github.com/jaeseongs95/veridger/blob/v10.0.0/docs/mcp.ko.md#첨부)", out)
        self.assertNotIn("(../", out)


class CommandLineTest(unittest.TestCase):
    """I0114-04: the command line: standard output, a file, and the failures."""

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

    def test_standard_output_gets_the_text_in_utf8_with_the_line_ends_of_the_note(self):
        status, out, err = self.run_main(TAG, "--root", str(self.root))
        self.assertEqual((status, err), (0, ""))
        self.assertEqual(out, self.expected.encode("utf-8"))

    def test_a_file_gets_the_text_and_its_folder_is_made(self):
        target = self.root / "out" / "notes.md"
        status, out, err = self.run_main(TAG, "--root", str(self.root), "-o", str(target), "--repo", "jaeseongs95/veridger")
        self.assertEqual((status, out, err), (0, b"", ""))
        self.assertEqual(target.read_bytes(), self.expected.encode("utf-8"))

    def test_the_repository_is_chosen_by_the_option(self):
        status, out, _ = self.run_main(TAG, "--root", str(self.root), "--repo", "owner/name")
        self.assertEqual(status, 0)
        self.assertIn(b"https://github.com/owner/name/blob/v11.0.2/docs/guide.md#start", out)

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

    def test_the_script_runs_as_a_program(self):
        script = Path(links.__file__)
        stdout = io.TextIOWrapper(io.BytesIO(), encoding="ascii")
        with patch.object(sys, "argv", [str(script), str(self.note), TAG, "--root", str(self.root)]), \
                patch.object(sys, "stdout", stdout), self.assertRaises(SystemExit) as stop:
            runpy.run_path(str(script), run_name="__main__")
        self.assertEqual(stop.exception.code, 0)
        stdout.flush()
        self.assertEqual(stdout.buffer.getvalue(), self.expected.encode("utf-8"))


if __name__ == "__main__":
    unittest.main()
