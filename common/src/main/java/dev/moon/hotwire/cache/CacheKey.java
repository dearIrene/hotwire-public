package dev.moon.hotwire.cache;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public record CacheKey(long high, long low) implements Comparable<CacheKey> {
    @Override
    public int compareTo(CacheKey other) {
        int first = Long.compareUnsigned(this.high, other.high);
        return first != 0 ? first : Long.compareUnsigned(this.low, other.low);
    }

    public static Builder of(String recipe) {
        return new Builder().add(recipe);
    }

    public static final class Builder {
        private static final MessageDigest SHA = findSha();

        private final MessageDigest digest;
        private final ByteBuffer number = ByteBuffer.allocate(Long.BYTES);

        private Builder() {
            this.digest = makeSha();
        }

        private static MessageDigest makeSha() {
            try {
                return (MessageDigest) SHA.clone();
            } catch (CloneNotSupportedException e) {
                return findSha();
            }
        }

        private static MessageDigest findSha() {
            try {
                return MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("this Java has no SHA-256", e);
            }
        }

        public Builder add(byte[] input) {
            this.digest.update(this.number.putInt(0, input.length).array(), 0, Integer.BYTES);
            this.digest.update(input);
            return this;
        }

        public Builder add(String input) {
            return this.add(input.getBytes(StandardCharsets.UTF_8));
        }

        public Builder add(long input) {
            this.digest.update(this.number.putInt(0, Long.BYTES).array(), 0, Integer.BYTES);
            this.digest.update(this.number.putLong(0, input).array());
            return this;
        }

        public CacheKey build() {
            ByteBuffer hash = ByteBuffer.wrap(this.digest.digest());
            return new CacheKey(hash.getLong(), hash.getLong());
        }
    }
}
