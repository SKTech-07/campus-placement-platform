package edu.campus.placement.core;

import edu.campus.placement.auth.AuthService.User;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.*;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
@SecurityRequirement(name="bearerAuth")
@Tag(name="Resumes")
class ResumeController {
    private static final String MINE="/students/me/resumes";
    private final ResumeService service;

    ResumeController(ResumeService service) { this.service=service; }

    @GetMapping(MINE)
    @Operation(summary="List my resumes",description="Sort by uploadedAt, id, isDefault, originalFileName or sizeBytes.")
    Pages<Resume.View> list(@AuthenticationPrincipal User user,@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size,@RequestParam(defaultValue="uploadedAt,desc") String sort) {
        return service.list(user,page,size,sort);
    }

    @PostMapping(value=MINE,consumes="multipart/form-data")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary="Upload a PDF",description="Up to five resumes. The first becomes the default. File limit 5 MiB.",
            requestBody=@io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,
                    content=@Content(mediaType="multipart/form-data",schema=@Schema(implementation=UploadForm.class))))
    Resume.View upload(@AuthenticationPrincipal User user,@RequestPart("file") Part file) throws IOException {
        return service.upload(user,file);
    }

    record UploadForm(@Schema(type="string",format="binary",requiredMode=Schema.RequiredMode.REQUIRED) String file) {}

    @PatchMapping(MINE+"/{id}/default")
    @Operation(summary="Make one of my resumes the default")
    Resume.View promote(@AuthenticationPrincipal User user,@PathVariable long id) {
        return service.promote(user,id);
    }

    @DeleteMapping(MINE+"/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary="Delete an unused resume",description="Deleting the default promotes the newest remaining resume.")
    void delete(@AuthenticationPrincipal User user,@PathVariable long id) {
        service.delete(user,id);
    }

    @GetMapping("/resumes/{id}/download")
    @Operation(summary="Download a resume",description="Owner, administrator or recruiter whose job received this exact resume. Audited.")
    @ApiResponse(responseCode="200",description="PDF attachment",
            content=@Content(mediaType="application/pdf",schema=@Schema(type="string",format="binary")))
    void download(@AuthenticationPrincipal User user,@PathVariable long id,HttpServletRequest request,
                  HttpServletResponse response) throws IOException {
        var download=service.download(user,id);
        try (var input=download.content()) {
            request.setAttribute("resumeApplication",download.applicationId());
            response.setContentType(ResumeUpload.PDF);
            response.setContentLengthLong(download.size());
            response.setHeader("Content-Disposition","attachment; filename=\"resume.pdf\"");
            response.setHeader("Cache-Control","private, no-store");
            if (input.transferTo(response.getOutputStream()) != download.size()) throw new IOException("Incomplete download");
            response.flushBuffer();
            request.setAttribute("resumeDelivered",true);
        }
    }
}
