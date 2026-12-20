package com.example.uploader;

import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.UploadedFile;
import io.javalin.http.staticfiles.Location;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

public class WebServer {

    private final JavaPlugin plugin;
    private final Path rootDir;
    private final int port;
    private final String password;
    private final long storageLimitBytes;
    private final Set<String> validTokens = ConcurrentHashMap.newKeySet();
    private Javalin app;

    public WebServer(JavaPlugin plugin, Path rootDir, int port, String password, long storageLimitBytes) {
        this.plugin = plugin;
        this.rootDir = rootDir;
        this.port = port;
        this.password = password;
        this.storageLimitBytes = storageLimitBytes;
    }

    public void start() {
        // Fix Paper's plugin ClassLoader so Javalin can find embedded web resources
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(plugin.getClass().getClassLoader());
        try {
            app = Javalin.create(config -> {
                config.staticFiles.add("/web", Location.CLASSPATH);
                config.jetty.multipartConfig.maxFileSize(2L * 1024 * 1024 * 1024); // 2 GB max upload
            });

            // Auth middleware for /api/* routes (except login)
            app.before("/api/*", ctx -> {
                if (ctx.path().equals("/api/login")) return;
                String token = ctx.cookie("uploader_session");
                if (token == null || !validTokens.contains(token)) {
                    ctx.status(401).json(Map.of("error", "Unauthorized"));
                }
            });

            // Auth Endpoints
            app.post("/api/login", this::handleLogin);
            app.post("/api/logout", this::handleLogout);

            // File Manager Endpoints
            app.get("/api/info", ctx -> ctx.json(Map.of(
                    "port", port,
                    "usedBytes", calculateDirectorySize(rootDir),
                    "limitBytes", storageLimitBytes
            )));
            app.get("/api/files", this::handleListFiles);
            app.post("/api/upload", this::handleUpload);
            app.post("/api/create-file", this::handleCreateFile);
            app.post("/api/create-folder", this::handleCreateFolder);
            app.post("/api/delete", this::handleDelete);
            app.post("/api/rename", this::handleRename);
            app.post("/api/paste", this::handlePaste);

            // Serve login page or dashboard on root
            app.get("/", ctx -> {
                String token = ctx.cookie("uploader_session");
                if (token == null || !validTokens.contains(token)) {
                    ctx.redirect("/login.html");
                } else {
                    ctx.redirect("/index.html");
                }
            });

            app.start("0.0.0.0", port);
            plugin.getLogger().info("File Uploader Web UI running on port " + port);
        } finally {
            Thread.currentThread().setContextClassLoader(original);
        }
    }

    public void stop() {
        if (app != null) {
            app.stop();
        }
    }

    private void handleLogin(Context ctx) {
        Map<String, String> body = ctx.bodyAsClass(Map.class);
        if (body != null && password.equals(body.get("password"))) {
            String token = UUID.randomUUID().toString();
            validTokens.add(token);
            ctx.cookie("uploader_session", token, 86400); // 24 hours
            ctx.json(Map.of("ok", true));
        } else {
            ctx.status(401).json(Map.of("error", "Invalid password"));
        }
    }

    private void handleLogout(Context ctx) {
        String token = ctx.cookie("uploader_session");
        if (token != null) validTokens.remove(token);
        ctx.removeCookie("uploader_session");
        ctx.json(Map.of("ok", true));
    }

    private void handleListFiles(Context ctx) throws IOException {
        String relPath = ctx.queryParam("path");
        Path dir = resolveSafe(relPath == null ? "" : relPath);
        if (!Files.isDirectory(dir)) {
            ctx.status(404).json(Map.of("error", "Directory not found"));
            return;
        }

        List> items = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path p : stream.toList()) {
                boolean isDir = Files.isDirectory(p);
                String name = p.getFileName().toString();
                String ext = "";
                if (!isDir && name.contains(".")) {
                    ext = name.substring(name.lastIndexOf('.')).toLowerCase();
                }
                long size = isDir ? calculateDirectorySize(p) : Files.size(p);
                Instant modified = Files.getLastModifiedTime(p).toInstant();

                Map<String, Object> item = new LinkedHashMap<>();
                item.put("name", name);
                item.put("isDir", isDir);
                item.put("size", size);
                item.put("type", isDir ? "Folder" : (ext.isEmpty() ? "File" : ext));
                item.put("modified", modified.toEpochMilli());
                items.add(item);
            }
        }
        items.sort(Comparator.comparing((Map<String, Object> m) -> !(Boolean) m.get("isDir"))
                .thenComparing(m -> ((String) m.get("name")).toLowerCase()));

        ctx.json(Map.of(
                "path", rootDir.relativize(dir).toString().replace("\\", "/"),
                "items", items
        ));
    }

    private void handleUpload(Context ctx) throws IOException {
        String relPath = ctx.formParam("path");
        Path targetDir = resolveSafe(relPath == null ? "" : relPath);
        List<UploadedFile> files = ctx.uploadedFiles("files");

        for (UploadedFile file : files) {
            String safeName = Paths.get(file.filename()).getFileName().toString();
            Path dest = targetDir.resolve(safeName).normalize();
            if (!dest.startsWith(rootDir)) continue;
            try (InputStream in = file.content()) {
                Files.copy(in, dest, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        ctx.json(Map.of("ok", true));
    }

    private void handleCreateFile(Context ctx) throws IOException {
        Map<String, String> body = ctx.bodyAsClass(Map.class);
        Path target = resolveSafe(combine(body.get("path"), body.get("name")));
        if (Files.exists(target)) {
            ctx.status(400).json(Map.of("error", "File already exists"));
            return;
        }
        Files.createFile(target);
        ctx.json(Map.of("ok", true));
    }

    private void handleCreateFolder(Context ctx) throws IOException {
        Map<String, String> body = ctx.bodyAsClass(Map.class);
        Path target = resolveSafe(combine(body.get("path"), body.get("name")));
        Files.createDirectories(target);
        ctx.json(Map.of("ok", true));
    }

    private void handleDelete(Context ctx) throws IOException {
        Map<String, String> body = ctx.bodyAsClass(Map.class);
        Path target = resolveSafe(body.get("target"));
        if (target.equals(rootDir)) {
            ctx.status(400).json(Map.of("error", "Cannot delete root folder"));
            return;
        }
        deleteRecursively(target);
        ctx.json(Map.of("ok", true));
    }

    private void handleRename(Context ctx) throws IOException {
        Map<String, String> body = ctx.bodyAsClass(Map.class);
        Path source = resolveSafe(body.get("target"));
        String newName = Paths.get(body.get("newName")).getFileName().toString();
        Path dest = source.resolveSibling(newName).normalize();
        if (!dest.startsWith(rootDir)) {
            ctx.status(403).json(Map.of("error", "Forbidden path"));
            return;
        }
        Files.move(source, dest, StandardCopyOption.REPLACE_EXISTING);
        ctx.json(Map.of("ok", true));
    }

    private void handlePaste(Context ctx) throws IOException {
        Map<String, String> body = ctx.bodyAsClass(Map.class);
        Path source = resolveSafe(body.get("source"));
        Path destDir = resolveSafe(body.get("destDir"));
        if (!Files.exists(source) || !Files.isDirectory(destDir)) {
            ctx.status(404).json(Map.of("error", "Source or destination not found"));
            return;
        }

        String baseName = source.getFileName().toString();
        Path dest = destDir.resolve(baseName).normalize();
        int counter = 1;
        while (Files.exists(dest)) {
            int dot = baseName.lastIndexOf('.');
            String name = (!Files.isDirectory(source) && dot > 0)
                    ? baseName.substring(0, dot) + " (" + counter + ")" + baseName.substring(dot)
                    : baseName + " (" + counter + ")";
            dest = destDir.resolve(name).normalize();
            counter++;
        }

        copyRecursively(source, dest);
        ctx.json(Map.of("ok", true));
    }

    private Path resolveSafe(String relPath) {
        String clean = relPath == null ? "" : relPath.replace("\\", "/").trim();
        while (clean.startsWith("/")) clean = clean.substring(1);
        Path resolved = rootDir.resolve(clean).normalize();
        if (!resolved.startsWith(rootDir)) {
            throw new SecurityException("Path traversal blocked: " + relPath);
        }
        return resolved;
    }

    private String combine(String dir, String name) {
        if (dir == null || dir.isEmpty()) return name;
        return dir + "/" + name;
    }

    private long calculateDirectorySize(Path dir) {
        final long[] size = {0};
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    size[0] += attrs.size();
                    return FileVisitResult.CONTINUE;
                }
                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {}
        return size[0];
    }

    private void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path)) return;
        Files.walkFileTree(path, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private void copyRecursively(Path source, Path target) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Path destDir = target.resolve(source.relativize(dir));
                Files.createDirectories(destDir);
                return FileVisitResult.CONTINUE;
            }
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, target.resolve(source.relativize(file)), StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
