// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import java.util.List;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * The two languages of the documents: where the README of each language is, how it names the table headers and the
 * language part of a release note, how it marks a removed item, and the statements it must make in its own words. The
 * facts themselves (tool names, commands, keys) are code and are the same in both.
 */
@RequiredArgsConstructor
@Getter(AccessLevel.PACKAGE)
enum Language {

    EN("README.md", "Tool", "Command", "Section", "English", false, "removed",
            List.of("ANSI SQL", "DBMS-specific", "JDBC driver", "bundled", "UTC", "sudo deploy/install.sh",
                    "deploy\\install.cmd", "macOS is not supported"),
            List.of("Highlights", "Upgrading & Breaking Changes", "Security", "Added", "Changed", "Deprecated", "Removed", "Fixed",
                    "Compatibility & Full Changelog")),
    KO("README.ko.md", "도구", "명령", "섹션", "한국어", true, "제거",
            List.of("ANSI SQL", "DBMS 고유", "JDBC 드라이버", "동봉", "UTC", "sudo deploy/install.sh",
                    "deploy\\install.cmd", "macOS는 지원하지 않습니다"),
            List.of("핵심 변경사항", "업그레이드 안내 및 호환성 변경", "보안 강화", "신규 기능", "개선 및 변경", "지원 중단 예정", "제거", "버그 수정",
                    "호환성 및 전체 변경 이력"));

    /** The README of this language at the root of the repository. */
    private final String readmeFile;
    /** First header cell of a table of MCP tools. */
    private final String toolHeader;
    /** First header cell of a table of ledger-cli commands. */
    private final String commandHeader;
    /** First header cell of the table of sections in the release note format. */
    private final String sectionHeader;
    /** The level-2 heading of this language in a file that holds both languages. */
    private final String partHeading;
    /** Whether the text of this language contains Hangul. */
    private final boolean writtenInHangul;
    /** Lower-case word that marks a removed item in a line. */
    private final String removedMarker;
    /** Statements the README must make (the DBMS wording and the command that installs the product). */
    private final List<String> requiredPhrases;
    /** The sections of a release note, in order, named in this language. */
    private final List<String> sections;

    /** The heading of the section that lists what was removed. */
    String removedHeading() {
        return sections.get(6);
    }

    /** The sentence of the old README that said the installer was planned: it is untrue now and must not be there (DOC-030). */
    String plannedInstallerSentence() {
        return switch (this) {
            case EN -> "installer is planned";
            case KO -> "설치기는 계획";
        };
    }

    Language other() {
        return switch (this) {
            case EN -> KO;
            case KO -> EN;
        };
    }

    Markdown readme() {
        return Markdown.of(Repository.read(readmeFile));
    }

    String guideFile() {
        return switch (this) {
            case EN -> "docs/guide.md";
            case KO -> "docs/guide.ko.md";
        };
    }

    List<String> guideFiles() {
        String suffix = this == KO ? ".ko.md" : ".md";
        return List.of(guideFile(), "docs/concepts" + suffix, "docs/mcp" + suffix, "docs/architecture" + suffix,
                "docs/installation" + suffix, "docs/administration" + suffix, "docs/client-hooks" + suffix,
                "docs/development" + suffix, "docs/user-guide" + suffix,
                "docs/workflows" + suffix, "docs/operations" + suffix, "docs/remote-mcp-clients" + suffix,
                "docs/test-adapters" + suffix, "docs/docker" + suffix, "docs/compatibility" + suffix);
    }

    Markdown guide() {
        return Markdown.of(String.join("\n\n", guideFiles().stream().map(Repository::read).toList()));
    }
}
