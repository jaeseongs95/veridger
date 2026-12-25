// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.function.IntPredicate;
import java.util.regex.PatternSyntaxException;

/**
 * A glob that a person gives a command, close to the syntax of {@link java.nio.file.FileSystem#getPathMatcher}: {@code *}
 * stands for any characters inside one folder, {@code **} for any characters, {@code ?} for one character of a name, {@code [a-z]} and
 * {@code [!a-z]} for one character of a set or outside it, and <code>{one,two}</code> for one of the texts. The matcher of the
 * JDK turns a glob into a regular expression, whose time can double with every wildcard; this one goes over the path once for
 * each element of the glob.
 *
 * <p>It differs from the matcher of the JDK on purpose. There is no escape: the commands read a backslash as a folder separator,
 * and a set of one character ({@code [*]}) stands for that character. The glob is held against the names of a path without its
 * root, so one that starts with a root matches nothing. Where the host takes two names that differ in case only for one, a
 * character matches its simple upper and lower case form and no further one.
 */
final class PathGlob {

    private static final char SEPARATOR = '/';
    private static final IntPredicate ANY = _ -> true;
    private static final IntPredicate IN_A_NAME = c -> c != SEPARATOR;
    /** Two names that differ in the case of their letters only are one name where the paths of the host say so. */
    private static final boolean ONE_CASE = Objects.equals(Path.of("a"), Path.of("A"));

    /** One part of a glob. */
    private sealed interface Element {

        /** The places of the path that this element can end at, when what comes before it ends at those in {@code reached}. */
        boolean[] after(boolean[] reached, int[] path);
    }

    private record One(IntPredicate accepted) implements Element {

        @Override
        public boolean[] after(boolean[] reached, int[] path) {
            boolean[] next = new boolean[reached.length];
            for (int i = 0; i < path.length; i++) {
                next[i + 1] = reached[i] && accepted.test(path[i]);
            }
            return next;
        }
    }

    private record Many(IntPredicate accepted) implements Element {

        @Override
        public boolean[] after(boolean[] reached, int[] path) {
            boolean[] next = reached.clone();
            for (int i = 0; i < path.length; i++) {
                next[i + 1] |= next[i] && accepted.test(path[i]);
            }
            return next;
        }
    }

    private record OneOf(List<List<Element>> choices) implements Element {

        @Override
        public boolean[] after(boolean[] reached, int[] path) {
            boolean[] next = new boolean[reached.length];
            for (List<Element> choice : choices) {
                boolean[] ends = afterAll(choice, reached, path);
                for (int i = 0; i < next.length; i++) {
                    next[i] |= ends[i];
                }
            }
            return next;
        }
    }

    private final String glob;
    private final int[] text;
    private int at;
    private final List<Element> elements;

    /**
     * @param glob the glob, with {@code /} between folders
     * @throws PatternSyntaxException when it is none
     */
    PathGlob(String glob) {
        this.glob = glob;
        this.text = glob.codePoints().toArray();
        this.elements = List.copyOf(read());
    }

    /** Whether the glob stands for the whole of {@code path}. */
    boolean matches(Path path) {
        StringJoiner names = new StringJoiner(String.valueOf(SEPARATOR));
        path.forEach(name -> names.add(name.toString()));
        int[] characters = names.toString().codePoints().toArray();
        boolean[] start = new boolean[characters.length + 1];
        start[0] = true;
        return afterAll(elements, start, characters)[characters.length];
    }

    private static boolean[] afterAll(List<Element> elements, boolean[] start, int[] path) {
        boolean[] reached = start;
        for (Element element : elements) {
            reached = element.after(reached, path);
        }
        return reached;
    }

    private List<Element> read() {
        List<Element> all = new ArrayList<>();
        while (at < text.length) {
            if (text[at] == '{') {
                at++;
                all.add(readChoices());
            } else {
                all.add(readElement());
            }
        }
        return all;
    }

    private OneOf readChoices() {
        List<List<Element>> choices = new ArrayList<>();
        List<Element> choice = new ArrayList<>();
        while (at < text.length) {
            if (text[at] == '{') {
                throw refused("a group in a group");
            }
            if (text[at] != ',' && text[at] != '}') {
                choice.add(readElement());
                continue;
            }
            choices.add(List.copyOf(choice));
            choice.clear();
            if (text[at++] == '}') {
                return new OneOf(List.copyOf(choices));
            }
        }
        throw refused("a group without its end");
    }

    private Element readElement() {
        int character = text[at++];
        return switch (character) {
            case '*' -> {
                boolean twice = at < text.length && text[at] == '*';
                if (twice) {
                    at++;
                }
                yield new Many(twice ? ANY : IN_A_NAME);
            }
            case '?' -> new One(IN_A_NAME);
            case '[' -> new One(readSet());
            default -> new One(new Characters(List.of(new Range(character, character))));
        };
    }

    /** The characters from {@code from} to {@code to}, both included. */
    private record Range(int from, int to) {
    }

    /** The characters of some ranges, on a host of one case in either case. */
    private record Characters(List<Range> ranges) implements IntPredicate {

        @Override
        public boolean test(int character) {
            return holds(character)
                    || ONE_CASE && (holds(Character.toUpperCase(character)) || holds(Character.toLowerCase(character)));
        }

        private boolean holds(int character) {
            for (Range range : ranges) {
                if (character >= range.from && character <= range.to) {
                    return true;
                }
            }
            return false;
        }
    }

    private IntPredicate readSet() {
        boolean outside = at < text.length && text[at] == '!';
        if (outside) {
            at++;
        }
        List<Range> ranges = new ArrayList<>();
        boolean afterRange = false;
        int first = at;
        while (at < text.length && text[at] != ']') {
            int from = text[at++];
            int to = from;
            if (from == '-' && afterRange) {
                throw refused("a range without its start");
            }
            boolean range = from != '-' && at + 1 < text.length && text[at] == '-' && text[at + 1] != ']';
            if (range) {
                to = text[at + 1];
                at += 2;
            }
            if (from == SEPARATOR || to == SEPARATOR || to < from) {
                throw refused("a set with a folder separator or a range that runs backwards");
            }
            ranges.add(new Range(from, to));
            // a '-' that stands for itself starts no range either
            afterRange = range || from == '-';
        }
        if (at == text.length || at == first) {
            throw refused("a set that is empty or without its end");
        }
        at++;
        IntPredicate set = new Characters(List.copyOf(ranges));
        return IN_A_NAME.and(outside ? set.negate() : set);
    }

    private PatternSyntaxException refused(String reason) {
        return new PatternSyntaxException(reason, glob, at);
    }
}
