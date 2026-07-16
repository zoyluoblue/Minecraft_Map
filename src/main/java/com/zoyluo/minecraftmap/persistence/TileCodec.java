package com.zoyluo.minecraftmap.persistence;

import com.zoyluo.minecraftmap.MapConstants;
import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.map.MapTileKey;
import com.zoyluo.minecraftmap.map.MapTileSnapshot;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

public final class TileCodec {
    private static final int MAGIC = 0x4D4D4150;
    private static final int MAX_PAYLOAD_BYTES = 4 * 1024 * 1024;
    private static final int HEADER_BYTES = 24;
    private static final int MAX_COMPRESSED_BYTES = 4 * 1024 * 1024;
    static final int MAX_ENCODED_FILE_BYTES = MAX_COMPRESSED_BYTES + HEADER_BYTES;
    private static final int MAX_PALETTE_ENTRIES = 65_536;
    private static final int MAX_IDENTIFIER_LENGTH = 512;

    public byte[] encode(MapTileSnapshot tile) throws IOException {
        byte[] payload = encodePayload(tile);
        CRC32 crc = new CRC32();
        crc.update(payload);

        ByteArrayOutputStream compressedBytes = new ByteArrayOutputStream(payload.length / 2);
        Deflater compressor = new Deflater(Deflater.BEST_SPEED);
        try {
            try (DeflaterOutputStream deflater = new DeflaterOutputStream(compressedBytes, compressor)) {
                deflater.write(payload);
            }
        } finally {
            compressor.end();
        }
        if (compressedBytes.size() > MAX_COMPRESSED_BYTES) {
            throw new IOException("Encoded tile exceeds file size limit: " + compressedBytes.size());
        }

        ByteArrayOutputStream fileBytes = new ByteArrayOutputStream(compressedBytes.size() + HEADER_BYTES);
        try (DataOutputStream output = new DataOutputStream(fileBytes)) {
            output.writeInt(MAGIC);
            output.writeInt(MapConstants.TILE_SCHEMA_VERSION);
            output.writeInt(payload.length);
            output.writeLong(crc.getValue());
            output.writeInt(compressedBytes.size());
            compressedBytes.writeTo(output);
        }
        return fileBytes.toByteArray();
    }

    public MapTileSnapshot decode(byte[] fileBytes) throws IOException {
        if (fileBytes.length > MAX_ENCODED_FILE_BYTES) {
            throw new IOException("Tile file exceeds size limit: " + fileBytes.length);
        }
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(fileBytes))) {
            if (input.readInt() != MAGIC) {
                throw new IOException("Invalid tile magic");
            }
            int schemaVersion = input.readInt();
            if (schemaVersion != MapConstants.TILE_SCHEMA_VERSION) {
                throw new UnsupportedDataVersionException(
                        "tile",
                        schemaVersion,
                        MapConstants.TILE_SCHEMA_VERSION
                );
            }
            int payloadLength = input.readInt();
            long expectedCrc = input.readLong();
            int compressedLength = input.readInt();
            if (payloadLength < 0 || payloadLength > MAX_PAYLOAD_BYTES) {
                throw new IOException("Invalid tile payload length: " + payloadLength);
            }
            if (compressedLength < 0 || compressedLength != input.available()) {
                throw new IOException("Invalid compressed tile length: " + compressedLength);
            }

            byte[] compressed = input.readNBytes(compressedLength);
            byte[] payload;
            try (InflaterInputStream inflater = new InflaterInputStream(new ByteArrayInputStream(compressed))) {
                payload = inflater.readNBytes(payloadLength + 1);
            }
            if (payload.length != payloadLength) {
                throw new IOException("Inflated tile length mismatch");
            }
            CRC32 crc = new CRC32();
            crc.update(payload);
            if (crc.getValue() != expectedCrc) {
                throw new IOException("Tile checksum mismatch");
            }
            return decodePayload(payload);
        } catch (EOFException truncated) {
            throw new IOException("Tile file is truncated", truncated);
        }
    }

    private byte[] encodePayload(MapTileSnapshot tile) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(1024 * 1024);
        try (DataOutputStream output = new DataOutputStream(bytes)) {
            writeText(output, tile.key().profileId());
            writeText(output, tile.key().dimensionId());
            output.writeByte(tile.key().layer().kind().ordinal());
            output.writeInt(tile.key().layer().index());
            output.writeInt(tile.key().tileX());
            output.writeInt(tile.key().tileZ());
            output.writeLong(tile.revision());
            writePalette(output, tile.biomePalette());
            writePalette(output, tile.blockPalette());
            for (int value : tile.argb()) {
                output.writeInt(value);
            }
            for (short value : tile.height()) {
                output.writeShort(value);
            }
            for (short value : tile.biomeIndex()) {
                output.writeShort(value);
            }
            for (short value : tile.blockIndex()) {
                output.writeShort(value);
            }
            output.write(tile.waterDepth());
            output.write(tile.flags());
        }
        if (bytes.size() > MAX_PAYLOAD_BYTES) {
            throw new IOException("Tile payload exceeds size limit: " + bytes.size());
        }
        return bytes.toByteArray();
    }

    private MapTileSnapshot decodePayload(byte[] payload) throws IOException {
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
            String profileId = readText(input);
            String dimensionId = readText(input);
            int kindOrdinal = input.readUnsignedByte();
            if (kindOrdinal >= MapLayer.Kind.values().length) {
                throw new IOException("Invalid map layer kind: " + kindOrdinal);
            }
            MapLayer layer;
            try {
                layer = new MapLayer(MapLayer.Kind.values()[kindOrdinal], input.readInt());
            } catch (IllegalArgumentException invalidLayer) {
                throw new IOException("Invalid map layer", invalidLayer);
            }
            MapTileKey key = new MapTileKey(profileId, dimensionId, layer, input.readInt(), input.readInt());
            long revision = input.readLong();
            List<String> biomes = readPalette(input);
            List<String> blocks = readPalette(input);
            int[] argb = new int[MapConstants.TILE_PIXELS];
            short[] heights = new short[MapConstants.TILE_PIXELS];
            short[] biomeIndex = new short[MapConstants.TILE_PIXELS];
            short[] blockIndex = new short[MapConstants.TILE_PIXELS];
            byte[] waterDepth = new byte[MapConstants.TILE_PIXELS];
            byte[] flags = new byte[MapConstants.TILE_PIXELS];
            for (int i = 0; i < argb.length; i++) {
                argb[i] = input.readInt();
            }
            for (int i = 0; i < heights.length; i++) {
                heights[i] = input.readShort();
            }
            for (int i = 0; i < biomeIndex.length; i++) {
                biomeIndex[i] = input.readShort();
                validatePaletteIndex(biomeIndex[i], biomes.size(), "biome");
            }
            for (int i = 0; i < blockIndex.length; i++) {
                blockIndex[i] = input.readShort();
                validatePaletteIndex(blockIndex[i], blocks.size(), "block");
            }
            input.readFully(waterDepth);
            input.readFully(flags);
            if (input.available() != 0) {
                throw new IOException("Tile payload contains trailing bytes");
            }
            return new MapTileSnapshot(
                    key,
                    revision,
                    argb,
                    heights,
                    biomeIndex,
                    blockIndex,
                    waterDepth,
                    flags,
                    biomes,
                    blocks
            );
        } catch (EOFException truncated) {
            throw new IOException("Tile payload is truncated", truncated);
        }
    }

    private static void writePalette(DataOutputStream output, List<String> palette) throws IOException {
        if (palette.isEmpty() || palette.size() > MAX_PALETTE_ENTRIES) {
            throw new IOException("Invalid palette size: " + palette.size());
        }
        output.writeInt(palette.size());
        for (String entry : palette) {
            writeText(output, entry);
        }
    }

    private static List<String> readPalette(DataInputStream input) throws IOException {
        int size = input.readInt();
        if (size <= 0 || size > MAX_PALETTE_ENTRIES) {
            throw new IOException("Invalid palette size: " + size);
        }
        List<String> palette = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            palette.add(readText(input));
        }
        return palette;
    }

    private static void writeText(DataOutputStream output, String text) throws IOException {
        if (text.isBlank() || text.length() > MAX_IDENTIFIER_LENGTH) {
            throw new IOException("Invalid stable text length");
        }
        output.writeUTF(text);
    }

    private static String readText(DataInputStream input) throws IOException {
        String text = input.readUTF();
        if (text.isBlank() || text.length() > MAX_IDENTIFIER_LENGTH) {
            throw new IOException("Invalid stable text length");
        }
        return text;
    }

    private static void validatePaletteIndex(short rawIndex, int size, String kind) throws IOException {
        if (Short.toUnsignedInt(rawIndex) >= size) {
            throw new IOException("Invalid " + kind + " palette index: " + Short.toUnsignedInt(rawIndex));
        }
    }
}
