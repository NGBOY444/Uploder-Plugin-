package com.example.uploader;

import org.bukkit.plugin.java.JavaPlugin;

public class UploaderPlugin extends JavaPlugin {

    private WebServer webServer;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!getDataFolder().exists()) {
            getDataFolder().mkdirs();
        }

        int port = getConfig().getInt("port", 8080);
        String password = getConfig().getString("password", "change-me-123");
        long storageLimitBytes = getConfig().getLong("storage-limit-mb", 5120L) * 1024L * 1024L;

        // Run Javalin on a separate thread so it never stalls the Minecraft server tick
        webServer = new WebServer(this, getDataFolder().toPath().toAbsolutePath().normalize(), port, password, storageLimitBytes);
        webServer.start();
    }

    @Override
    public void onDisable() {
        if (webServer != null) {
            webServer.stop();
        }
    }
}
