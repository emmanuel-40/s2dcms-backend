package com.myproject.S2dcms.controller;

import com.myproject.S2dcms.Service.SupabaseStorageService;
import com.myproject.S2dcms.model.Message;
import com.myproject.S2dcms.repository.MessageRepo;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Serves stored uploads from a single place, whichever backend wrote them.
 *
 * Profile images are public. Complaint attachments are not: SecurityConfig requires an access
 * cookie for /uploads/attachments/**, and this controller additionally checks that the signed-in
 * student or department owns the complaint the file belongs to. Files that are not referenced by
 * a message are denied, so guessing a UUID-prefixed name is not enough to read it.
 *
 * When Supabase Storage is configured the bytes come from the PRIVATE bucket using the
 * service-role key, which is why the bucket never has to be public and the browser only ever
 * sees the "/uploads/..." URLs it has always used. Without it (local development and tests)
 * the same URL is served from `file.dir`.
 */
@RestController
public class UploadedFileController {

    private static final String PROFILE_FOLDER = "profile";
    private static final String ATTACHMENTS_FOLDER = "attachments";
    private static final Set<String> ALLOWED_FOLDERS = Set.of(PROFILE_FOLDER, ATTACHMENTS_FOLDER);

    private final SupabaseStorageService supabaseStorage;
    private final MessageRepo messageRepo;

    @Value("${file.dir}")
    private String uploadDir;

    public UploadedFileController(SupabaseStorageService supabaseStorage, MessageRepo messageRepo) {
        this.supabaseStorage = supabaseStorage;
        this.messageRepo = messageRepo;
    }

    @GetMapping("/uploads/{folder}/{filename:.+}")
    public ResponseEntity<byte[]> get(@PathVariable String folder,
                                      @PathVariable String filename,
                                      Authentication authentication) {

        if (!ALLOWED_FOLDERS.contains(folder) || !isSafeFilename(filename)) {
            return ResponseEntity.notFound().build();
        }

        if (ATTACHMENTS_FOLDER.equals(folder)
                && !canAccessAttachment("/uploads/" + folder + "/" + filename, authentication)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        byte[] bytes = supabaseStorage.isConfigured()
                ? supabaseStorage.download(folder, filename)
                : readLocal(folder, filename);

        if (bytes == null || bytes.length == 0) {
            return ResponseEntity.notFound().build();
        }

        CacheControl cache = ATTACHMENTS_FOLDER.equals(folder)
                ? CacheControl.noStore()
                : CacheControl.maxAge(Duration.ofDays(30)).cachePublic();

        return ResponseEntity.ok()
                .contentType(mediaTypeFor(filename))
                .cacheControl(cache)
                .body(bytes);
    }

    /** Local-disk fallback for development and tests. Returns null when absent. */
    private byte[] readLocal(String folder, String filename) {
        try {
            Path path = Paths.get(uploadDir, folder).toAbsolutePath().normalize().resolve(filename);
            return Files.exists(path) ? Files.readAllBytes(path) : null;
        } catch (IOException | InvalidPathException e) {
            return null;
        }
    }

    /**
     * Files are shared, not signed per user, so only public profile images may use a public
     * cache. Attachment bytes must never be retained by a shared proxy after one user fetches
     * them.
     */
    private boolean canAccessAttachment(String storedPath, Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            return false;
        }

        Optional<Message> message = messageRepo.findFirstByAttachmentPathOrReplyAttachmentPath(
                storedPath, storedPath);

        /* Fail closed: an attachment with no owning complaint is not downloadable. */
        if (message.isEmpty()) {
            return false;
        }

        if (hasAuthority(authentication, "ROLE_ADMIN")) {
            return true;
        }

        String email = authentication.getName();

        if (hasAuthority(authentication, "ROLE_STUDENT")) {
            return message.get().getStudent() != null
                    && email.equalsIgnoreCase(message.get().getStudent().getEmail());
        }

        if (hasAuthority(authentication, "ROLE_DEPARTMENT")) {
            return message.get().getDepartment() != null
                    && email.equalsIgnoreCase(message.get().getDepartment().getEmail());
        }

        return false;
    }

    private boolean hasAuthority(Authentication authentication, String authority) {
        return authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(authority::equals);
    }

    /** Rejects path separators, traversal segments and absolute names from a URL path variable. */
    private boolean isSafeFilename(String filename) {
        if (filename == null || filename.isBlank()) {
            return false;
        }

        try {
            Path path = Paths.get(filename).normalize();
            return !path.isAbsolute()
                    && path.getNameCount() == 1
                    && filename.equals(path.getFileName().toString())
                    && !filename.startsWith("..");
        } catch (InvalidPathException e) {
            return false;
        }
    }

    /**
     * Derives the content type from the extension rather than trusting anything the client sent,
     * and only for the file types uploads actually accept. Anything unrecognised is served as
     * octet-stream so a browser will download it instead of trying to render it.
     */
    private MediaType mediaTypeFor(String filename) {
        String lower = filename.toLowerCase();

        Map<String, MediaType> types = Map.of(
                "png", MediaType.IMAGE_PNG,
                "jpg", MediaType.IMAGE_JPEG,
                "jpeg", MediaType.IMAGE_JPEG,
                "pdf", MediaType.APPLICATION_PDF,
                "doc", MediaType.parseMediaType("application/msword"),
                "docx", MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        );

        int dot = lower.lastIndexOf('.');
        if (dot < 0) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }

        return types.getOrDefault(lower.substring(dot + 1), MediaType.APPLICATION_OCTET_STREAM);
    }
}
