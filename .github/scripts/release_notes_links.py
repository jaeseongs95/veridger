# SPDX-License-Identifier: AGPL-3.0-or-later
"""Turn the repository-relative links of a release note into links that are fixed to the tag of the release.

A release note (``docs/release-notes/<version>.md``) links to the documents of the repository with relative paths
(``../installation.md#verifying-a-release``): they work in the repository and break on the page of a GitHub Release, where a
relative path is resolved against ``/releases/`` and does not name a version of the document. The text of the release page is
the note with every such link replaced by ``https://github.com/<owner>/<repository>/blob/<tag>/<path>``.

    python3 release_notes_links.py docs/release-notes/12.0.0.md v12.0.0 [--repo owner/name] [-o output.md]

The script reads the note and writes the text for the release page (to standard output, or to the file of ``-o``). It uses the
standard library only, so it runs on a developer PC as well as on the runner of the release workflow. A link that leaves the
repository (more ``..`` than there are folders) is an error, so a broken link is never published.
"""

import argparse
import posixpath
import re
import sys
from collections.abc import Sequence
from pathlib import Path
from urllib.parse import quote

DEFAULT_REPOSITORY = "jaeseongs95/veridger"
TAG = re.compile(r"v\d+\.\d+\.\d+")
REPOSITORY = re.compile(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")
SCHEME = re.compile(r"[A-Za-z][A-Za-z0-9+.-]*:")
FENCE = re.compile(r"^ {0,3}(`{3,}|~{3,})")
CODE_SPAN = re.compile(r"(`+)(?:(?!\1)[\s\S])*?\1(?!`)")
# [id]: target "title": matched by the opening definition marker, followed by non-regex target scanning.
REFERENCE_HEAD = re.compile(r"^ {0,3}\[[^\]\n]+\]:\s*")
# <a href="target"> and <img src="target"> inside a note
HTML_ATTRIBUTE = re.compile(r"(?P<head>\b(?:href|src)\s*=\s*[\"'])(?P<target>[^\"']*)(?P<tail>[\"'])", re.IGNORECASE)


class LinkError(ValueError):
    """A link of the note cannot be fixed to the tag: it points out of the repository."""


def absolute_link(target: str, folder: str, tag: str, repository: str) -> str:
    """The link to the same file at the tag, or the target itself when it is not a path of the repository.

    ``folder`` is the folder of the note inside the repository (``docs/release-notes``). A target with a scheme
    (``https:``, ``mailto:``), one that starts with ``//``, and one that is only a fragment (``#heading``) or empty are left as
    they are. A target that ends with ``/`` is a folder and goes to ``tree``; any other path goes to ``blob``.
    """
    if not target or target.startswith(("#", "//")) or SCHEME.match(target):
        return target
    path, hash_mark, fragment = target.partition("#")
    path, question_mark, query = path.partition("?")
    if not path:
        return target
    joined = path.lstrip("/") if path.startswith("/") else posixpath.join(folder, path)
    normal = posixpath.normpath(joined)
    if normal == ".." or normal.startswith("../"):
        raise LinkError(f"the link {target!r} leaves the repository (from {folder})")
    if normal == ".":
        normal = ""
    kind = "tree" if path.endswith("/") or not normal else "blob"
    link = f"https://github.com/{repository}/{kind}/{tag}/{quote(normal, safe='/@+~._-')}"
    if path.endswith("/") and normal:
        link += "/"
    return link + (question_mark + query) + (hash_mark + fragment)


def _fix_target(target: str, folder: str, tag: str, repository: str) -> str:
    wrapped = target.startswith("<") and target.endswith(">")
    fixed = absolute_link(target[1:-1] if wrapped else target, folder, tag, repository)
    return f"<{fixed}>" if wrapped else fixed


def _fix(match: re.Match[str], folder: str, tag: str, repository: str) -> str:
    return match.group("head") + _fix_target(match.group("target"), folder, tag, repository) + match.group("tail")


def _rewrite_reference_definition(line: str, folder: str, tag: str, repository: str) -> str | None:
    definition = REFERENCE_HEAD.match(line)
    if not definition:
        return None
    head = definition.group()
    rest = line[definition.end():]
    if not rest:
        return None
    if rest.startswith("<"):
        gt = rest.find(">")
        if gt != -1:
            return head + _fix_target(rest[:gt + 1], folder, tag, repository) + rest[gt + 1:]
    end = 0
    while end < len(rest) and not rest[end].isspace():
        end += 1
    return head + _fix_target(rest[:end], folder, tag, repository) + rest[end:]


def _rewrite_inline_links(text: str, folder: str, tag: str, repository: str) -> str:
    out: list[str] = []
    pos = 0
    length = len(text)
    while pos < length:
        idx = text.find("](", pos)
        if idx == -1:
            out.append(text[pos:])
            break
        t_start = idx + 2
        while t_start < length and text[t_start].isspace():
            t_start += 1
        if t_start >= length:
            out.append(text[pos:])
            break
        if text[t_start] == "<":
            gt = text.find(">", t_start + 1)
            if gt == -1:
                out.append(text[pos:idx + 2])
                pos = idx + 2
                continue
            t_end = gt + 1
        else:
            t_end = t_start
            while t_end < length and not text[t_end].isspace() and text[t_end] not in ")<>":
                t_end += 1
            if t_end == t_start:
                out.append(text[pos:idx + 2])
                pos = idx + 2
                continue
        close = text.find(")", t_end)
        if close == -1:
            out.append(text[pos:idx + 2])
            pos = idx + 2
            continue
        out.append(text[pos:t_start])
        out.append(_fix_target(text[t_start:t_end], folder, tag, repository))
        out.append(text[t_end:close + 1])
        pos = close + 1
    return "".join(out)


def _rewrite_line(line: str, folder: str, tag: str, repository: str) -> str:
    """One line outside a fenced block: the links in it, except those inside code spans."""
    definition = _rewrite_reference_definition(line, folder, tag, repository)
    if definition is not None:
        return definition
    out: list[str] = []
    last = 0
    for span in CODE_SPAN.finditer(line):
        out.append(_rewrite_text(line[last:span.start()], folder, tag, repository))
        out.append(span.group())
        last = span.end()
    out.append(_rewrite_text(line[last:], folder, tag, repository))
    return "".join(out)


def _rewrite_text(text: str, folder: str, tag: str, repository: str) -> str:
    text = _rewrite_inline_links(text, folder, tag, repository)
    return HTML_ATTRIBUTE.sub(lambda match: _fix(match, folder, tag, repository), text)


def rewrite(text: str, folder: str, tag: str, repository: str = DEFAULT_REPOSITORY) -> str:
    """The text of the note with the relative links fixed to the tag; fenced code blocks and code spans stay as written."""
    if not TAG.fullmatch(tag):
        raise ValueError(f"the tag must look like v11.0.0, not {tag!r}")
    if not REPOSITORY.fullmatch(repository):
        raise ValueError(f"the repository must look like owner/name, not {repository!r}")
    folder = posixpath.normpath(folder.strip("/"))
    out: list[str] = []
    fence: str | None = None
    for line in text.splitlines(keepends=True):
        body = line.rstrip("\r\n")
        ending = line[len(body):]
        marker = FENCE.match(body)
        if fence is None and marker:
            fence = marker.group(1)
        elif fence is not None and marker and marker.group(1)[0] == fence[0] and len(marker.group(1)) >= len(fence) \
                and body.strip() == marker.group(1):
            fence = None
        elif fence is None:
            body = _rewrite_line(body, folder, tag, repository)
        out.append(body + ending)
    return "".join(out)


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Fix the relative links of a release note to the tag of the release.")
    parser.add_argument("note", type=Path, help="the release note, for example docs/release-notes/12.0.0.md")
    parser.add_argument("tag", help="the tag of the release, for example v12.0.0")
    parser.add_argument("--repo", default=DEFAULT_REPOSITORY, help="owner/name of the GitHub repository")
    parser.add_argument("--root", type=Path, default=Path.cwd(),
                        help="the root of the repository, to find the folder of the note (default: the working directory)")
    parser.add_argument("-o", "--output", type=Path, help="write the text here instead of to standard output")
    args = parser.parse_args(argv)
    try:
        folder = args.note.resolve().parent.relative_to(args.root.resolve()).as_posix()
        text = rewrite(args.note.read_text(encoding="utf-8"), folder, args.tag, args.repo)
    except (OSError, ValueError) as failure:
        print(f"release_notes_links: {failure}", file=sys.stderr)
        return 1
    data = text.encode("utf-8")
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_bytes(data)
    else:
        sys.stdout.buffer.write(data)
        sys.stdout.buffer.flush()
    return 0


if __name__ == "__main__":
    sys.exit(main())
