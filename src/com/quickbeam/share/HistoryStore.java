package com.quickbeam.share;

import android.content.Context;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.List;

/**
 * Persistent local transfer history stored in app-private storage.
 */
public class HistoryStore {

    private static final String FILE_NAME = "transfer_history_v1.tsv";

    public static final class Record {
        public final long timestampMs;
        public final boolean outgoing;
        public final String peerName;
        public final String fileName;
        public final long sizeBytes;
        public final boolean verified;
        public final String uriString;
        public final String mimeType;

        public Record(long timestampMs, boolean outgoing, String peerName, String fileName,
                      long sizeBytes, boolean verified, String uriString, String mimeType) {
            this.timestampMs = timestampMs;
            this.outgoing = outgoing;
            this.peerName = peerName;
            this.fileName = fileName;
            this.sizeBytes = sizeBytes;
            this.verified = verified;
            this.uriString = uriString != null ? uriString : "";
            this.mimeType = mimeType != null ? mimeType : "*/*";
        }
    }

    private final File file;
    private final List<Record> records = new ArrayList<>();

    public HistoryStore(Context ctx) {
        this.file = new File(ctx.getFilesDir(), FILE_NAME);
        load();
    }

    public synchronized void load() {
        records.clear();
        if (!file.exists()) return;
        try (BufferedReader br = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = br.readLine()) != null) {
                String[] p = line.split("\t", -1);
                if (p.length < 8) continue;
                try {
                    records.add(new Record(
                            Long.parseLong(p[0]),
                            "OUT".equals(p[1]),
                            p[2], p[3],
                            Long.parseLong(p[4]),
                            "1".equals(p[5]),
                            p[6], p[7]));
                } catch (NumberFormatException ignored) {
                }
            }
        } catch (Exception ignored) {
        }
    }

    public synchronized void add(Record r) {
        records.add(0, r);
        if (records.size() > 200) records.subList(200, records.size()).clear();
        save();
    }

    public synchronized List<Record> getAll() {
        return new ArrayList<>(records);
    }

    public synchronized void removeAt(int index) {
        if (index >= 0 && index < records.size()) {
            records.remove(index);
            save();
        }
    }

    public synchronized void clear() {
        records.clear();
        save();
    }

    private synchronized void save() {
        try (BufferedWriter bw = new BufferedWriter(new FileWriter(file))) {
            for (Record r : records) {
                bw.write(r.timestampMs + "\t"
                        + (r.outgoing ? "OUT" : "IN") + "\t"
                        + clean(r.peerName) + "\t"
                        + clean(r.fileName) + "\t"
                        + r.sizeBytes + "\t"
                        + (r.verified ? "1" : "0") + "\t"
                        + clean(r.uriString) + "\t"
                        + clean(r.mimeType));
                bw.newLine();
            }
        } catch (Exception ignored) {
        }
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ');
    }
}
