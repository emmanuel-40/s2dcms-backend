package com.myproject.S2dcms.controller;

import com.myproject.S2dcms.Service.SupabaseStorageService;
import com.myproject.S2dcms.model.Department;
import com.myproject.S2dcms.model.Message;
import com.myproject.S2dcms.model.Student;
import com.myproject.S2dcms.repository.MessageRepo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Attachment URLs used to be public. The owner checks here ensure the stable "/uploads/..."
 * shape can stay while only the student who sent the complaint or the department that received
 * it can actually read the bytes.
 */
@ExtendWith(MockitoExtension.class)
class UploadedFileControllerTest {

    private static final String ATTACHMENT_PATH = "/uploads/attachments/evidence.pdf";
    private static final String STUDENT_EMAIL = "owner@student.com";
    private static final String DEPARTMENT_EMAIL = "dept@example.com";

    @TempDir
    Path tempDir;

    @Mock
    private SupabaseStorageService supabaseStorage;

    @Mock
    private MessageRepo messageRepo;

    @InjectMocks
    private UploadedFileController controller;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() throws IOException {
        ReflectionTestUtils.setField(controller, "uploadDir", tempDir.toString());
        Files.createDirectories(tempDir.resolve("attachments"));
        Files.write(tempDir.resolve("attachments").resolve("evidence.pdf"),
                "evidence".getBytes(StandardCharsets.UTF_8));
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void ownerStudentCanDownloadAttachment() throws Exception {
        when(messageRepo.findFirstByAttachmentPathOrReplyAttachmentPath(ATTACHMENT_PATH, ATTACHMENT_PATH))
                .thenReturn(Optional.of(complaint()));

        mockMvc.perform(get(ATTACHMENT_PATH)
                        .principal(authentication(STUDENT_EMAIL, "STUDENT")))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    void otherStudentCannotDownloadAttachment() throws Exception {
        when(messageRepo.findFirstByAttachmentPathOrReplyAttachmentPath(ATTACHMENT_PATH, ATTACHMENT_PATH))
                .thenReturn(Optional.of(complaint()));

        mockMvc.perform(get(ATTACHMENT_PATH)
                        .principal(authentication("other@student.com", "STUDENT")))
                .andExpect(status().isForbidden());
    }

    @Test
    void assignedDepartmentCanDownloadAttachment() throws Exception {
        when(messageRepo.findFirstByAttachmentPathOrReplyAttachmentPath(ATTACHMENT_PATH, ATTACHMENT_PATH))
                .thenReturn(Optional.of(complaint()));

        mockMvc.perform(get(ATTACHMENT_PATH)
                        .principal(authentication(DEPARTMENT_EMAIL, "DEPARTMENT")))
                .andExpect(status().isOk());
    }

    @Test
    void unrelatedDepartmentCannotDownloadAttachment() throws Exception {
        when(messageRepo.findFirstByAttachmentPathOrReplyAttachmentPath(ATTACHMENT_PATH, ATTACHMENT_PATH))
                .thenReturn(Optional.of(complaint()));

        mockMvc.perform(get(ATTACHMENT_PATH)
                        .principal(authentication("other@dept.com", "DEPARTMENT")))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminCanDownloadAnyAttachment() throws Exception {
        when(messageRepo.findFirstByAttachmentPathOrReplyAttachmentPath(ATTACHMENT_PATH, ATTACHMENT_PATH))
                .thenReturn(Optional.of(complaint()));

        mockMvc.perform(get(ATTACHMENT_PATH)
                        .principal(authentication("admin@example.com", "ADMIN")))
                .andExpect(status().isOk());
    }

    @Test
    void attachmentWithoutAnOwningComplaintIsDenied() throws Exception {
        when(messageRepo.findFirstByAttachmentPathOrReplyAttachmentPath(ATTACHMENT_PATH, ATTACHMENT_PATH))
                .thenReturn(Optional.empty());

        mockMvc.perform(get(ATTACHMENT_PATH)
                        .principal(authentication(STUDENT_EMAIL, "STUDENT")))
                .andExpect(status().isForbidden());
    }

    @Test
    void profileImagesStayPublic() throws Exception {
        Path profileDir = tempDir.resolve("profile");
        Files.createDirectories(profileDir);
        Files.write(profileDir.resolve("portrait.png"), "image".getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(get("/uploads/profile/portrait.png"))
                .andExpect(status().isOk())
                .andExpect(result -> assertTrue(
                        result.getResponse().getHeader("Cache-Control").contains("public"),
                        "profile images may use a public cache"));
    }

    private Authentication authentication(String email, String role) {
        return new UsernamePasswordAuthenticationToken(
                email,
                null,
                List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }

    private Message complaint() {
        Student student = new Student();
        student.setEmail(STUDENT_EMAIL);

        Department department = new Department();
        department.setEmail(DEPARTMENT_EMAIL);

        Message message = new Message();
        message.setStudent(student);
        message.setDepartment(department);
        return message;
    }
}
