package com.example.modpackupdater.network;

/**
 * One mod entry of {@link Manifest}.
 *
 * @param fileName      jar file name inside {@code mods/}
 * @param remoteVersion version advertised for that jar
 * @param downloadUrl   absolute release asset URL
 * @param sha256        expected SHA-256 of the jar, lower case hex
 */
public record ManifestMod(String fileName, String remoteVersion, String downloadUrl, String sha256) {
}
