package net.coreprotect.database.clickhouse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import net.coreprotect.shaded.clickhouse.data.format.BinaryStreamUtils;

final class ClickHouseRowBinaryBuffer implements AutoCloseable {
    private static final UUID ZERO_UUID = new UUID(0L, 0L);
    private final ClickHouseRowBinaryBuffer.RowBuffer rows = new ClickHouseRowBinaryBuffer.RowBuffer();
    private final Map<String, Integer> columnIndexes = new HashMap<>();
    private final String[] types;
    private final Object[] defaults;
    private final Object[] values;
    private final List<ClickHouseRowBinaryBuffer.RowSpan> rowSpans = new ArrayList<>();
    private boolean sealed;
    private boolean rowStarted;

    ClickHouseRowBinaryBuffer(List<String> columns, List<String> types) {
        if (columns.size() == types.size() && !columns.isEmpty()) {
            this.types = types.toArray(new String[0]);
            this.defaults = new Object[types.size()];
            this.values = new Object[types.size()];

            for (int index = 0; index < columns.size(); index++) {
                String column = columns.get(index);
                if (this.columnIndexes.put(column, index) != null) {
                    throw new IllegalArgumentException("Duplicate ClickHouse RowBinary column: " + column);
                }

                this.defaults[index] = defaultValue(types.get(index));
            }
        } else {
            throw new IllegalArgumentException("ClickHouse RowBinary columns and types must have the same non-zero size");
        }
    }

    void beginRow() {
        this.ensureWritable();
        if (this.rowStarted) {
            throw new IllegalStateException("ClickHouse RowBinary row is already active");
        }

        System.arraycopy(this.defaults, 0, this.values, 0, this.defaults.length);
        this.rowStarted = true;
    }

    void beginRow(String[] retainedColumns) {
        Object[] retained = new Object[retainedColumns.length];

        for (int index = 0; index < retainedColumns.length; index++) {
            retained[index] = this.values[this.columnIndexes.get(retainedColumns[index])];
        }

        this.beginRow();

        for (int index = 0; index < retainedColumns.length; index++) {
            this.set(retainedColumns[index], retained[index]);
        }
    }

    Object get(String column) {
        this.requireActiveRow();
        return this.values[this.columnIndexes.get(column)];
    }

    void set(String column, Object value) {
        this.ensureWritable();
        this.requireActiveRow();
        Integer index = this.columnIndexes.get(column);
        if (index == null) {
            throw new IllegalArgumentException("Unknown ClickHouse RowBinary column: " + column);
        }

        this.values[index] = value;
    }

    void commitRow(String description) throws SQLException {
        this.commitRow(description, 0);
    }

    int commitRow(String description, int partitionId) throws SQLException {
        this.ensureWritable();
        this.requireActiveRow();
        if (partitionId < 0) {
            throw new IllegalArgumentException("ClickHouse row partition IDs cannot be negative");
        }

        int start = this.rows.size();

        try {
            for (int index = 0; index < this.values.length; index++) {
                this.writeValue(this.types[index], this.values[index]);
            }

            this.rowSpans.add(new ClickHouseRowBinaryBuffer.RowSpan(partitionId, start, this.rows.size() - start));
            this.rowStarted = false;
            return start;
        } catch (IOException | RuntimeException exception) {
            this.rows.truncate(start);
            this.rowStarted = false;
            Arrays.fill(this.values, null);
            throw new SQLException("Failed to encode ClickHouse " + description, exception);
        }
    }

    void seal() {
        this.ensureWritable();
        if (this.rowStarted) {
            throw new IllegalStateException("ClickHouse RowBinary row is incomplete");
        }

        Arrays.fill(this.values, null);
        this.sealed = true;
    }

    InputStream openStream() {
        if (!this.sealed) {
            throw new IllegalStateException("ClickHouse RowBinary buffer is not sealed");
        } else {
            return this.rows.openStream();
        }
    }

    InputStream openStream(int partitionId) {
        if (!this.sealed) {
            throw new IllegalStateException("ClickHouse RowBinary buffer is not sealed");
        } else if (partitionId < 0) {
            throw new IllegalArgumentException("ClickHouse row partition IDs cannot be negative");
        } else {
            return this.rows.openStream(this.rowSpans, partitionId);
        }
    }

    int checkpoint() {
        this.ensureWritable();
        if (this.rowStarted) {
            throw new IllegalStateException("Cannot checkpoint an incomplete ClickHouse RowBinary row");
        } else {
            return this.rows.size();
        }
    }

    void restore(int checkpoint) {
        if (this.sealed) {
            throw new IllegalStateException("ClickHouse RowBinary buffer is sealed");
        }

        if (checkpoint >= 0 && checkpoint <= this.rows.size()) {
            this.rows.truncate(checkpoint);

            while (!this.rowSpans.isEmpty()) {
                ClickHouseRowBinaryBuffer.RowSpan span = this.rowSpans.get(this.rowSpans.size() - 1);
                if (span.start + span.length <= checkpoint) {
                    break;
                }

                this.rowSpans.remove(this.rowSpans.size() - 1);
            }

            this.rowStarted = false;
        } else {
            throw new IllegalArgumentException("Invalid ClickHouse RowBinary checkpoint");
        }
    }

    @Override
    public void close() {
        this.sealed = true;
        this.rows.reset();
        this.rowSpans.clear();
        Arrays.fill(this.values, null);
    }

    private void ensureWritable() {
        if (this.sealed) {
            throw new IllegalStateException("ClickHouse RowBinary buffer is sealed");
        }
    }

    private void requireActiveRow() {
        if (!this.rowStarted) {
            throw new IllegalStateException("ClickHouse RowBinary row is not active");
        }
    }

    private void writeValue(String declaredType, Object value) throws IOException {
        String type = declaredType;
        if (type.startsWith("Nullable(") && type.endsWith(")")) {
            if (value == null) {
                BinaryStreamUtils.writeNull(this.rows);
                return;
            }

            BinaryStreamUtils.writeNonNull(this.rows);
            type = type.substring(9, type.length() - 1);
        } else if (value == null) {
            throw new IllegalArgumentException("Non-nullable ClickHouse value cannot be null");
        }

        if (type.startsWith("LowCardinality(") && type.endsWith(")")) {
            type = type.substring(15, type.length() - 1);
        }

        switch (type) {
            case "UUID":
                BinaryStreamUtils.writeUuid(this.rows, (UUID)value);
                return;
            case "String":
                if (value instanceof byte[]) {
                    BinaryStreamUtils.writeString(this.rows, (byte[])value);
                } else {
                    BinaryStreamUtils.writeString(this.rows, (String)value);
                }

                return;
            case "UInt8":
                BinaryStreamUtils.writeUnsignedInt8(this.rows, unsignedInt8(value));
                return;
            case "UInt32":
                BinaryStreamUtils.writeUnsignedInt32(this.rows, unsignedInt32(value));
                return;
            case "UInt64":
                BinaryStreamUtils.writeUnsignedInt64(this.rows, unsignedInt64(value));
                return;
            case "Int32":
                BinaryStreamUtils.writeInt32(this.rows, int32(value));
                return;
            case "Int64":
                BinaryStreamUtils.writeInt64(this.rows, ((Number)value).longValue());
                return;
            case "Float32":
                BinaryStreamUtils.writeFloat32(this.rows, ((Number)value).floatValue());
                return;
            case "Float64":
                BinaryStreamUtils.writeFloat64(this.rows, ((Number)value).doubleValue());
                return;
            case "DateTime64(3, 'UTC')":
                BinaryStreamUtils.writeDateTime64(this.rows, (LocalDateTime)value, 3, TimeZone.getTimeZone("UTC"));
                return;
            default:
                throw new IllegalArgumentException("Unsupported ClickHouse RowBinary type: " + declaredType);
        }
    }

    private static int unsignedInt8(Object value) {
        long number = ((Number)value).longValue();
        if (number >= 0L && number <= 255L) {
            return (int)number;
        } else {
            throw new IllegalArgumentException("ClickHouse UInt8 value is out of range: " + number);
        }
    }

    private static long unsignedInt32(Object value) {
        long number = ((Number)value).longValue();
        if (number >= 0L && number <= 4294967295L) {
            return number;
        } else {
            throw new IllegalArgumentException("ClickHouse UInt32 value is out of range: " + number);
        }
    }

    private static long unsignedInt64(Object value) {
        long number = ((Number)value).longValue();
        if (number < 0L) {
            throw new IllegalArgumentException("ClickHouse UInt64 value is out of range: " + number);
        } else {
            return number;
        }
    }

    private static int int32(Object value) {
        long number = ((Number)value).longValue();
        if (number >= -2147483648L && number <= 2147483647L) {
            return (int)number;
        } else {
            throw new IllegalArgumentException("ClickHouse Int32 value is out of range: " + number);
        }
    }

    private static Object defaultValue(String type) {
        if (type.startsWith("Nullable(")) {
            return null;
        } else if (type.equals("UUID")) {
            return ZERO_UUID;
        } else if (type.contains("String")) {
            return "";
        } else if (type.equals("Float32")) {
            return 0.0F;
        } else if (type.equals("Float64")) {
            return 0.0;
        } else if (type.equals("DateTime64(3, 'UTC')")) {
            return LocalDateTime.of(1970, 1, 1, 0, 0);
        } else {
            return !type.equals("UInt64") && !type.equals("Int64") ? 0 : 0L;
        }
    }

    private static final class PartitionInputStream extends InputStream {
        private final byte[] data;
        private final List<ClickHouseRowBinaryBuffer.RowSpan> spans;
        private final int partitionId;
        private int spanIndex;
        private int spanOffset;

        private PartitionInputStream(byte[] data, List<ClickHouseRowBinaryBuffer.RowSpan> spans, int partitionId) {
            this.data = data;
            this.spans = spans;
            this.partitionId = partitionId;
        }

        @Override
        public int read() {
            ClickHouseRowBinaryBuffer.RowSpan span = this.currentSpan();
            return span == null ? -1 : this.data[span.start + this.spanOffset++] & 0xFF;
        }

        @Override
        public int read(byte[] output, int offset, int length) {
            if (output == null) {
                throw new NullPointerException("output");
            }

            if (offset >= 0 && length >= 0 && length <= output.length - offset) {
                if (length == 0) {
                    return 0;
                }

                int copied = 0;

                while (length > 0) {
                    ClickHouseRowBinaryBuffer.RowSpan span = this.currentSpan();
                    if (span == null) {
                        return copied == 0 ? -1 : copied;
                    }

                    int count = Math.min(length, span.length - this.spanOffset);
                    System.arraycopy(this.data, span.start + this.spanOffset, output, offset, count);
                    this.spanOffset += count;
                    offset += count;
                    length -= count;
                    copied += count;
                }

                return copied;
            } else {
                throw new IndexOutOfBoundsException();
            }
        }

        private ClickHouseRowBinaryBuffer.RowSpan currentSpan() {
            while (this.spanIndex < this.spans.size()) {
                ClickHouseRowBinaryBuffer.RowSpan span = this.spans.get(this.spanIndex);
                if (span.partitionId == this.partitionId && this.spanOffset < span.length) {
                    return span;
                }

                this.spanIndex++;
                this.spanOffset = 0;
            }

            return null;
        }
    }

    private static final class RowBuffer extends ByteArrayOutputStream {
        private InputStream openStream() {
            return new ByteArrayInputStream(this.buf, 0, this.count);
        }

        private InputStream openStream(List<ClickHouseRowBinaryBuffer.RowSpan> spans, int partitionId) {
            return new ClickHouseRowBinaryBuffer.PartitionInputStream(this.buf, spans, partitionId);
        }

        private void truncate(int size) {
            this.count = size;
        }
    }

    private static final class RowSpan {
        private final int partitionId;
        private final int start;
        private final int length;

        private RowSpan(int partitionId, int start, int length) {
            this.partitionId = partitionId;
            this.start = start;
            this.length = length;
        }
    }
}
