/**
 * File download: HTTP transfer into the staging directory, streaming SHA-256 verification, and
 * the atomic rename that publishes a staged jar. Never writes into {@code mods/}.
 */
package com.example.modpackupdater.download;
