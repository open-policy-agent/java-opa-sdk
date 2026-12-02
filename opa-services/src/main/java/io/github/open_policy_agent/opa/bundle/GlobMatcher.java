package io.github.open_policy_agent.opa.bundle;

import java.nio.charset.StandardCharsets;

/**
 * Path matcher implementing Go's {@code filepath.Match} semantics, used for {@code
 * signing.exclude_files} patterns.
 *
 * <p>Go's matcher is deliberately <em>not</em> a shell glob or Java's {@link
 * java.nio.file.PathMatcher}: {@code *} and {@code ?} never match the {@code /} separator, there is
 * no {@code **}, and its character-class syntax is stricter than most (only {@code ^} negates, and
 * an empty or unterminated class is a malformed pattern rather than a literal). This is a port of
 * Go's algorithm rather than a translation to an equivalent regex, because a pattern that
 * over-matches silently drops files from signature verification.
 *
 * <p>Supported syntax:
 *
 * <ul>
 *   <li>{@code *} — any run of non-separator characters, including empty
 *   <li>{@code ?} — exactly one non-separator character
 *   <li>{@code [abc]}, {@code [a-z]}, {@code [^abc]} — non-empty character class, optionally negated
 *   <li>{@code \x} — a literal {@code x}
 * </ul>
 *
 * <p>Malformed patterns never match. Go returns an error for them, but OPA's exclusion check
 * discards it and treats the file as not excluded, so the safe outcome — verify the file — is the
 * one that carries over.
 *
 * <p>Like Go, matching runs over the UTF-8 bytes of pattern and name: {@code ?} and character
 * classes consume one whole character, but a {@code *} retries one <em>byte</em> at a time, so a
 * later {@code ?} can land inside a multi-byte character and consume a single byte of it. Matching
 * over UTF-16 {@code char}s or code points instead would disagree with Go on non-ASCII names.
 */
final class GlobMatcher {

  private static final byte SEPARATOR = '/';
  private static final int RUNE_ERROR = 0xFFFD;

  private GlobMatcher() {}

  /** Signals a malformed pattern, mapped to "no match" at the API boundary. */
  private static final class BadPatternException extends RuntimeException {
    BadPatternException() {
      super(null, null, false, false); // no message or stack trace: purely control flow
    }
  }

  /** Whether {@code name} matches {@code pattern}. */
  static boolean matches(String pattern, String name) {
    try {
      return match(pattern.getBytes(StandardCharsets.UTF_8), name.getBytes(StandardCharsets.UTF_8));
    } catch (BadPatternException e) {
      return false;
    }
  }

  private static boolean match(byte[] pattern, byte[] name) {
    int p = 0;
    int n = 0;
    while (p < pattern.length) {
      // Split off the next chunk: an optional leading run of '*' followed by a star-free segment.
      boolean star = false;
      while (p < pattern.length && pattern[p] == '*') {
        p++;
        star = true;
      }
      int chunkStart = p;
      p = scanChunkEnd(pattern, p);
      int chunkEnd = p;

      if (star && chunkStart == chunkEnd) {
        // A trailing '*' matches the rest of the name, but never across a separator.
        return indexOfSeparator(name, n) < 0;
      }

      int after = matchChunk(pattern, chunkStart, chunkEnd, name, n);
      // Accept this position only if the chunk consumed the whole name or more pattern remains;
      // otherwise fall through to the star loop, which may find a longer match.
      if (after >= 0 && (after == name.length || p < pattern.length)) {
        n = after;
        continue;
      }

      // No match at this position. A preceding '*' lets us retry further along the name, but never
      // past a separator.
      int skipped = star ? matchAfterStar(pattern, chunkStart, chunkEnd, p, name, n) : -1;
      if (skipped < 0) {
        return false;
      }
      n = skipped;
    }
    return n == name.length;
  }

  /**
   * Retry {@code chunk} at each byte position after {@code n}, as Go's star backtracking does.
   *
   * @param patternEnd index just past the chunk's own end, used to tell whether it is the last chunk
   * @return the index in {@code name} just past the match, or {@code -1} if no position matches
   */
  private static int matchAfterStar(
      byte[] pattern, int chunkStart, int chunkEnd, int patternEnd, byte[] name, int n) {
    for (int i = n; i < name.length && name[i] != SEPARATOR; i++) {
      int t = matchChunk(pattern, chunkStart, chunkEnd, name, i + 1);
      // The last chunk must consume the whole name; a short match here means keep looking.
      if (t >= 0 && !(patternEnd == pattern.length && t < name.length)) {
        return t;
      }
    }
    return -1;
  }

  private static int indexOfSeparator(byte[] name, int from) {
    for (int i = from; i < name.length; i++) {
      if (name[i] == SEPARATOR) {
        return i;
      }
    }
    return -1;
  }

  /**
   * Find the end of the star-free chunk starting at {@code p} — the next unescaped {@code *} that is
   * not inside a character class, or the end of the pattern.
   */
  private static int scanChunkEnd(byte[] pattern, int p) {
    boolean inRange = false;
    int i = p;
    while (i < pattern.length) {
      byte c = pattern[i];
      if (c == '\\') {
        // Malformedness is diagnosed in matchChunk; here we only skip the escaped byte.
        i++;
      } else if (c == '[') {
        inRange = true;
      } else if (c == ']') {
        inRange = false;
      } else if (c == '*' && !inRange) {
        return i;
      }
      i++;
    }
    return pattern.length;
  }

  /**
   * Match a star-free chunk against {@code name} starting at {@code n}.
   *
   * <p>Mirrors Go's {@code matchChunk}: once the match has failed, the rest of the chunk is still
   * parsed so that a malformed pattern is reported as such rather than as a plain non-match.
   *
   * @return the index in {@code name} just past the match, or {@code -1} if it does not match
   * @throws BadPatternException if the chunk is malformed
   */
  private static int matchChunk(byte[] pattern, int start, int end, byte[] name, int n) {
    boolean failed = false;
    int p = start;
    while (p < end) {
      if (!failed && n >= name.length) {
        failed = true;
      }
      byte pc = pattern[p];
      if (pc == '[') {
        int c = 0;
        if (!failed) {
          long rune = decodeRune(name, n, name.length);
          c = runeValue(rune);
          n += runeWidth(rune);
        }
        p++;
        boolean negated = false;
        if (p < end && pattern[p] == '^') {
          negated = true;
          p++;
        }
        boolean match = false;
        int ranges = 0;
        while (true) {
          if (p < end && pattern[p] == ']' && ranges > 0) {
            p++;
            break;
          }
          long lo = getEsc(pattern, p, end);
          p += runeWidth(lo);
          long hi = lo;
          if (pattern[p] == '-') {
            p++;
            hi = getEsc(pattern, p, end);
            p += runeWidth(hi);
          }
          if (runeValue(lo) <= c && c <= runeValue(hi)) {
            match = true;
          }
          ranges++;
        }
        // A character class can match the separator — unlike '*' and '?'.
        failed = failed || (match == negated);
      } else if (pc == '?') {
        if (!failed) {
          failed = name[n] == SEPARATOR;
          n += runeWidth(decodeRune(name, n, name.length));
        }
        p++;
      } else {
        if (pc == '\\') {
          p++;
          if (p >= end) {
            throw new BadPatternException();
          }
        }
        // Literals compare a single byte, so a multi-byte character is matched byte by byte.
        if (!failed) {
          failed = pattern[p] != name[n];
          n++;
        }
        p++;
      }
    }
    return failed ? -1 : n;
  }

  /**
   * Go's {@code getEsc}: read one class member at {@code p}, which may not start with {@code -} or
   * {@code ]}, may be backslash-escaped, and must be followed by more of the class.
   *
   * @return the member as a packed rune (see {@link #decodeRune}), its width including any escape
   * @throws BadPatternException if the member is malformed or the class is never closed
   */
  private static long getEsc(byte[] pattern, int p, int end) {
    if (p >= end || pattern[p] == '-' || pattern[p] == ']') {
      throw new BadPatternException();
    }
    int escape = 0;
    if (pattern[p] == '\\') {
      escape = 1;
      if (p + 1 >= end) {
        throw new BadPatternException();
      }
    }
    long rune = decodeRune(pattern, p + escape, end);
    if (runeValue(rune) == RUNE_ERROR && runeWidth(rune) == 1) {
      throw new BadPatternException();
    }
    int width = escape + runeWidth(rune);
    if (p + width >= end) {
      throw new BadPatternException(); // class was never closed
    }
    return pack(runeValue(rune), width);
  }

  /**
   * Go's {@code utf8.DecodeRuneInString}: decode the character starting at {@code i}, yielding
   * {@code U+FFFD} with width 1 when {@code i} is not the start of a valid UTF-8 sequence — which a
   * star retry landing mid-character produces.
   *
   * @return the code point and its byte width, packed into a {@code long}
   */
  private static long decodeRune(byte[] b, int i, int end) {
    int b0 = b[i] & 0xFF;
    if (b0 < 0x80) {
      return pack(b0, 1);
    }
    int width;
    int cp;
    int min;
    if (b0 >= 0xC2 && b0 <= 0xDF) {
      width = 2;
      cp = b0 & 0x1F;
      min = 0x80;
    } else if (b0 >= 0xE0 && b0 <= 0xEF) {
      width = 3;
      cp = b0 & 0x0F;
      min = 0x800;
    } else if (b0 >= 0xF0 && b0 <= 0xF4) {
      width = 4;
      cp = b0 & 0x07;
      min = 0x10000;
    } else {
      return pack(RUNE_ERROR, 1);
    }
    if (i + width > end) {
      return pack(RUNE_ERROR, 1);
    }
    for (int k = 1; k < width; k++) {
      int bk = b[i + k] & 0xFF;
      if ((bk & 0xC0) != 0x80) {
        return pack(RUNE_ERROR, 1);
      }
      cp = (cp << 6) | (bk & 0x3F);
    }
    if (cp < min || cp > Character.MAX_CODE_POINT || (cp >= 0xD800 && cp <= 0xDFFF)) {
      return pack(RUNE_ERROR, 1);
    }
    return pack(cp, width);
  }

  private static long pack(int rune, int width) {
    return ((long) rune << 8) | width;
  }

  private static int runeValue(long packed) {
    return (int) (packed >>> 8);
  }

  private static int runeWidth(long packed) {
    return (int) (packed & 0xFF);
  }
}
