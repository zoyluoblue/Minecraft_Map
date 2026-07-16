package com.zoyluo.minecraftmap.persistence;

import com.zoyluo.minecraftmap.MapConstants;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;

final class CaveLayerRetentionCodec {
    private static final int MAGIC = 0x4D4D434C;
    static final int MAX_FILE_BYTES = 64 * 1024;
    private static final int MAX_IDENTIFIER_LENGTH = 512;

    byte[] encode(CaveLayerRetention retention) throws IOException {
        ByteArrayOutputStream payloadBytes = new ByteArrayOutputStream(8 * 1024);
        try (DataOutputStream output = new DataOutputStream(payloadBytes)) {
            writeText(output, retention.key().profileId());
            writeText(output, retention.key().dimensionId());
            output.writeInt(retention.key().tileX());
            output.writeInt(retention.key().tileZ());

            int entryCount = (int) retention.entries().stream().filter(layers -> !layers.isEmpty()).count();
            output.writeShort(entryCount);
            for (int slot = 0; slot < CaveLayerRetention.CHUNKS_PER_TILE; slot++) {
                List<Integer> layers = retention.entries().get(slot);
                if (layers.isEmpty()) {
                    continue;
                }
                output.writeShort(slot);
                output.writeByte(layers.size());
                for (int layer : layers) {
                    output.writeInt(layer);
                }
            }
        }
        byte[] payload = payloadBytes.toByteArray();
        if (payload.length > MAX_FILE_BYTES - 20) {
            throw new IOException("Cave retention payload exceeds file size limit");
        }

        CRC32 crc = new CRC32();
        crc.update(payload);
        ByteArrayOutputStream fileBytes = new ByteArrayOutputStream(payload.length + 20);
        try (DataOutputStream output = new DataOutputStream(fileBytes)) {
            output.writeInt(MAGIC);
            output.writeInt(MapConstants.CAVE_RETENTION_SCHEMA_VERSION);
            output.writeInt(payload.length);
            output.writeLong(crc.getValue());
            output.write(payload);
        }
        return fileBytes.toByteArray();
    }

    CaveLayerRetention decode(byte[] fileBytes) throws IOException {
        if (fileBytes.length > MAX_FILE_BYTES) {
            throw new IOException("Cave retention file exceeds size limit");
        }
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(fileBytes))) {
            if (input.readInt() != MAGIC) {
                throw new IOException("Invalid cave retention magic");
            }
            int schemaVersion = input.readInt();
            if (schemaVersion != MapConstants.CAVE_RETENTION_SCHEMA_VERSION) {
                throw new UnsupportedDataVersionException(
                        "cave retention",
                        schemaVersion,
                        MapConstants.CAVE_RETENTION_SCHEMA_VERSION
                );
            }
            int payloadLength = input.readInt();
            long expectedCrc = input.readLong();
            if (payloadLength < 0 || payloadLength != input.available()) {
                throw new IOException("Invalid cave retention payload length");
            }
            byte[] payload = input.readNBytes(payloadLength);
            CRC32 crc = new CRC32();
            crc.update(payload);
            if (crc.getValue() != expectedCrc) {
                throw new IOException("Cave retention checksum mismatch");
            }
            return decodePayload(payload);
        } catch (EOFException truncated) {
            throw new IOException("Cave retention file is truncated", truncated);
        }
    }

    private CaveLayerRetention decodePayload(byte[] payload) throws IOException {
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
            CaveLayerRetention.Key key;
            try {
                key = new CaveLayerRetention.Key(
                        readText(input),
                        readText(input),
                        input.readInt(),
                        input.readInt()
                );
            } catch (IllegalArgumentException invalidIdentity) {
                throw new IOException("Invalid cave retention identity", invalidIdentity);
            }
            int entryCount = input.readUnsignedShort();
            if (entryCount > CaveLayerRetention.CHUNKS_PER_TILE) {
                throw new IOException("Invalid cave retention entry count: " + entryCount);
            }
            List<List<Integer>> entries = new ArrayList<>(CaveLayerRetention.CHUNKS_PER_TILE);
            for (int index = 0; index < CaveLayerRetention.CHUNKS_PER_TILE; index++) {
                entries.add(List.of());
            }
            for (int entry = 0; entry < entryCount; entry++) {
                int slot = input.readUnsignedShort();
                if (slot >= CaveLayerRetention.CHUNKS_PER_TILE || !entries.get(slot).isEmpty()) {
                    throw new IOException("Invalid or duplicate cave retention chunk slot: " + slot);
                }
                int layerCount = input.readUnsignedByte();
                if (layerCount <= 0 || layerCount > MapConstants.MAX_CAVE_LAYERS_PER_CHUNK) {
                    throw new IOException("Invalid retained cave layer count: " + layerCount);
                }
                List<Integer> layers = new ArrayList<>(layerCount);
                for (int layer = 0; layer < layerCount; layer++) {
                    int layerIndex = input.readInt();
                    if (layers.contains(layerIndex)) {
                        throw new IOException("Duplicate retained cave layer: " + layerIndex);
                    }
                    layers.add(layerIndex);
                }
                entries.set(slot, List.copyOf(layers));
            }
            if (input.available() != 0) {
                throw new IOException("Cave retention payload contains trailing bytes");
            }
            try {
                return CaveLayerRetention.fromOrdered(key, entries);
            } catch (IllegalArgumentException invalid) {
                throw new IOException("Invalid cave retention payload", invalid);
            }
        } catch (EOFException truncated) {
            throw new IOException("Cave retention payload is truncated", truncated);
        }
    }

    private static void writeText(DataOutputStream output, String text) throws IOException {
        if (text.isBlank() || text.length() > MAX_IDENTIFIER_LENGTH) {
            throw new IOException("Invalid cave retention stable text length");
        }
        output.writeUTF(text);
    }

    private static String readText(DataInputStream input) throws IOException {
        String text = input.readUTF();
        if (text.isBlank() || text.length() > MAX_IDENTIFIER_LENGTH) {
            throw new IOException("Invalid cave retention stable text length");
        }
        return text;
    }
}
