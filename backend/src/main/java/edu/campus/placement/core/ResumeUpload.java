package edu.campus.placement.core;

import edu.campus.placement.common.ApiFailure;
import jakarta.servlet.http.Part;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;

record ResumeUpload(String fileName, long size) {
    static final int LIMIT = 5_242_880;
    static final String PDF = "application/pdf";

    static String key(long studentId) {
        return "resumes/"+studentId+"/"+UUID.randomUUID()+".pdf";
    }

    static ResumeUpload validate(Part file) throws IOException {
        // The outer multipart length includes boundaries and headers. Only the part is limited to 5 MiB.
        String declared = file.getHeader("Content-Length");
        if (declared != null) {
            try {
                long length = Long.parseLong(declared);
                if (length > LIMIT) throw tooLarge();
                if (length < 0) throw new NumberFormatException();
            } catch (NumberFormatException e) {
                throw ApiFailure.invalid("file","Invalid file length");
            }
        }
        if (file.getSize() > LIMIT) throw tooLarge();
        byte[] signature;
        int count;
        try (var input = file.getInputStream()) {
            signature = input.readNBytes(5);
            count = signature.length;
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer,0,Math.min(buffer.length,LIMIT+1-count))) != -1) {
                count += read;
                if (count > LIMIT) throw tooLarge();
            }
        }
        String name = file.getSubmittedFileName();
        if (name == null || !name.toLowerCase(Locale.ROOT).endsWith(".pdf")
                || !PDF.equalsIgnoreCase(file.getContentType())
                || !Arrays.equals(signature,"%PDF-".getBytes(StandardCharsets.US_ASCII))) {
            throw new ApiFailure(HttpStatus.UNSUPPORTED_MEDIA_TYPE,"UNSUPPORTED_FILE_TYPE","A PDF file is required");
        }
        if (name.length()>255 || name.contains("/") || name.contains("\\") || name.chars().anyMatch(Character::isISOControl))
            throw ApiFailure.invalid("file","Invalid file name");
        return new ResumeUpload(name,count);
    }

    private static ApiFailure tooLarge() {
        return new ApiFailure(HttpStatus.PAYLOAD_TOO_LARGE,"FILE_TOO_LARGE","Maximum file size is 5 MB");
    }
}
