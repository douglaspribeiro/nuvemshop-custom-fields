package br.com.nuvemcustomfields.service;

public interface OptionImageStorage {
    boolean enabled();
    String bucket();
    String prefix();
    void put(String bucket, String key, byte[] image);
    java.io.InputStream read(String bucket, String key);
    String readUrl(String bucket, String key);
    void delete(String bucket, String key);
}
