package io.verifiedworkflow.core.property;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Random;

/**
 * Blood-inspired deterministic choice tape recording every nondeterministic draw,
 * supporting delta-debugging shrinking and compact vw1_<base64url> replay tokens.
 */
public final class ChoiceTape {

    private static final String TOKEN_PREFIX = "vw1_";
    private static final int MAX_DECODED_CHOICES = 1_000_000;
    private static final String STRING_ALPHABET =
            "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_- ";

    private final Random rng;
    private final int maxLength;
    private final long[] fixedChoices;
    private long[] consumed;
    private int cursor;

    private ChoiceTape(Random rng, int maxLength, long[] fixedChoices) {
        this.rng = rng;
        this.maxLength = maxLength;
        this.fixedChoices = fixedChoices;
        int initialCapacity = fixedChoices != null
                ? Math.max(16, fixedChoices.length)
                : Math.min(Math.max(16, maxLength), 256);
        this.consumed = new long[initialCapacity];
        this.cursor = 0;
    }

    public static ChoiceTape random(Random rng, int maxLength) {
        if (rng == null) {
            throw new IllegalArgumentException("rng must not be null");
        }
        if (maxLength < 0) {
            throw new IllegalArgumentException("maxLength must be >= 0, got: " + maxLength);
        }
        return new ChoiceTape(rng, maxLength, null);
    }

    public static ChoiceTape of(long... choices) {
        if (choices == null) {
            throw new IllegalArgumentException("choices must not be null");
        }
        for (int i = 0; i < choices.length; i++) {
            if (choices[i] < 0L) {
                throw new IllegalArgumentException(
                        "Choice at index " + i + " must be >= 0, got: " + choices[i]);
            }
        }
        return new ChoiceTape(null, choices.length, choices.clone());
    }

    public static ChoiceTape decodeToken(String replayToken) {
        if (replayToken == null || !replayToken.startsWith(TOKEN_PREFIX)) {
            throw new IllegalArgumentException(
                    "Invalid replay token: must be non-null and start with '" + TOKEN_PREFIX + "'");
        }
        String payload = replayToken.substring(TOKEN_PREFIX.length());
        if (payload.isEmpty()) {
            throw new IllegalArgumentException("Invalid replay token: empty payload");
        }
        for (int i = 0; i < payload.length(); i++) {
            char ch = payload.charAt(i);
            boolean valid = (ch >= 'A' && ch <= 'Z')
                    || (ch >= 'a' && ch <= 'z')
                    || (ch >= '0' && ch <= '9')
                    || ch == '-'
                    || ch == '_';
            if (!valid) {
                throw new IllegalArgumentException(
                        "Invalid replay token: illegal Base64URL character '" + ch + "'");
            }
        }

        final byte[] bytes;
        try {
            bytes = Base64.getUrlDecoder().decode(payload);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid replay token: malformed Base64URL", e);
        }
        if (bytes.length == 0) {
            throw new IllegalArgumentException("Invalid replay token: empty binary payload");
        }

        int[] pos = new int[] {0};
        long countLong = readVarint(bytes, pos);
        if (countLong < 0L || countLong > MAX_DECODED_CHOICES || countLong > bytes.length - pos[0]) {
            throw new IllegalArgumentException(
                    "Invalid replay token: declared choice count " + countLong + " exceeds payload");
        }
        int count = (int) countLong;
        long[] decoded = new long[count];
        for (int i = 0; i < count; i++) {
            if (pos[0] >= bytes.length) {
                throw new IllegalArgumentException(
                        "Invalid replay token: truncated payload at choice " + i + " of " + count);
            }
            decoded[i] = readVarint(bytes, pos);
        }
        if (pos[0] != bytes.length) {
            throw new IllegalArgumentException(
                    "Invalid replay token: unexpected trailing bytes (" + (bytes.length - pos[0]) + ")");
        }
        return ChoiceTape.of(decoded);
    }

    public String encodeToken() {
        return encodeChoices(consumedChoices());
    }

    static String encodeChoices(long[] choices) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(16, choices.length * 2 + 4));
        writeVarint(out, choices.length);
        for (long c : choices) {
            if (c < 0L) {
                throw new IllegalArgumentException("Cannot encode negative choice: " + c);
            }
            writeVarint(out, c);
        }
        return TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray());
    }

    public int chooseInt(int minInclusive, int maxInclusive) {
        if (minInclusive > maxInclusive) {
            throw new IllegalArgumentException(
                    "minInclusive (" + minInclusive + ") must be <= maxInclusive (" + maxInclusive + ")");
        }
        long span = (long) maxInclusive - (long) minInclusive + 1L;
        long raw = nextChoice(span);
        if (span == 1L) {
            return minInclusive;
        }
        long offset = Math.floorMod(raw, span);
        return (int) ((long) minInclusive + offset);
    }

    public boolean chooseBoolean() {
        return (nextChoice(2L) & 1L) == 1L;
    }

    public <T> T chooseFrom(List<T> items) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("items must not be null or empty");
        }
        int idx = chooseInt(0, items.size() - 1);
        return items.get(idx);
    }

    public BigDecimal chooseBigDecimal(long minUnscaled, long maxUnscaled, int scale) {
        if (minUnscaled > maxUnscaled) {
            throw new IllegalArgumentException(
                    "minUnscaled (" + minUnscaled + ") must be <= maxUnscaled (" + maxUnscaled + ")");
        }
        long unscaled = chooseLong(minUnscaled, maxUnscaled);
        return BigDecimal.valueOf(unscaled, scale);
    }

    public String chooseString(int maxLength) {
        if (maxLength < 0) {
            throw new IllegalArgumentException("maxLength must be >= 0, got: " + maxLength);
        }
        int len = chooseInt(0, maxLength);
        if (len == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(len);
        int alphabetSize = STRING_ALPHABET.length();
        for (int i = 0; i < len; i++) {
            int charIdx = chooseInt(0, alphabetSize - 1);
            sb.append(STRING_ALPHABET.charAt(charIdx));
        }
        return sb.toString();
    }

    long chooseLong(long minInclusive, long maxInclusive) {
        if (minInclusive > maxInclusive) {
            throw new IllegalArgumentException(
                    "minInclusive (" + minInclusive + ") must be <= maxInclusive (" + maxInclusive + ")");
        }
        if (minInclusive == maxInclusive) {
            nextChoice(1L);
            return minInclusive;
        }
        BigInteger minBi = BigInteger.valueOf(minInclusive);
        BigInteger spanBi = BigInteger.valueOf(maxInclusive).subtract(minBi).add(BigInteger.ONE);
        if (spanBi.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) <= 0) {
            long span = spanBi.longValueExact();
            long raw = nextChoice(span);
            long offset = Math.floorMod(raw, span);
            return minInclusive + offset;
        }
        long hi = nextChoiceUnbounded();
        long lo = nextChoice(2L);
        BigInteger rawBi = BigInteger.valueOf(hi).shiftLeft(1).or(BigInteger.valueOf(lo & 1L));
        BigInteger offsetBi = rawBi.mod(spanBi);
        return minBi.add(offsetBi).longValueExact();
    }

    public long[] consumedChoices() {
        return Arrays.copyOf(consumed, cursor);
    }

    public int choicesConsumed() {
        return cursor;
    }

    private long nextChoice(long bound) {
        long raw;
        if (fixedChoices != null) {
            if (cursor >= fixedChoices.length) {
                throw new TapeExhaustedException();
            }
            raw = fixedChoices[cursor];
        } else {
            if (cursor >= maxLength) {
                throw new TapeExhaustedException();
            }
            if (bound <= 1L) {
                raw = 0L;
            } else {
                raw = (rng.nextLong() & Long.MAX_VALUE) % bound;
            }
        }
        recordConsumed(raw);
        return raw;
    }

    private long nextChoiceUnbounded() {
        long raw;
        if (fixedChoices != null) {
            if (cursor >= fixedChoices.length) {
                throw new TapeExhaustedException();
            }
            raw = fixedChoices[cursor];
        } else {
            if (cursor >= maxLength) {
                throw new TapeExhaustedException();
            }
            raw = rng.nextLong() & Long.MAX_VALUE;
        }
        recordConsumed(raw);
        return raw;
    }

    private void recordConsumed(long raw) {
        if (cursor == consumed.length) {
            consumed = Arrays.copyOf(consumed, Math.max(16, consumed.length * 2));
        }
        consumed[cursor++] = raw;
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7FL) != 0L) {
            out.write((int) ((v & 0x7FL) | 0x80L));
            v >>>= 7;
        }
        out.write((int) (v & 0x7FL));
    }

    private static long readVarint(byte[] bytes, int[] pos) {
        long result = 0L;
        int shift = 0;
        while (true) {
            if (pos[0] >= bytes.length) {
                throw new IllegalArgumentException("Invalid replay token: truncated varint");
            }
            int b = bytes[pos[0]++] & 0xFF;
            if (shift == 63) {
                throw new IllegalArgumentException("Invalid replay token: varint overflow");
            }
            result |= (long) (b & 0x7F) << shift;
            if (result < 0L) {
                throw new IllegalArgumentException("Invalid replay token: negative decoded choice");
            }
            if ((b & 0x80) == 0) {
                return result;
            }
            shift += 7;
        }
    }

    static final class TapeExhaustedException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        TapeExhaustedException() {
            super(null, null, false, false);
        }
    }
}
