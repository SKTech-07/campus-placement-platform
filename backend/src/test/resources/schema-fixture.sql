INSERT INTO users (id, full_name, email, password_hash, role, created_at, updated_at) VALUES
(1,'Student','student@example.test','fixture','STUDENT',NOW(3),NOW(3)),
(2,'Recruiter','recruiter@example.test','fixture','RECRUITER',NOW(3),NOW(3)),
(3,'Admin','admin@example.test','fixture','ADMIN',NOW(3),NOW(3)),
(4,'Other student','other@example.test','fixture','STUDENT',NOW(3),NOW(3));
INSERT INTO refresh_tokens (user_id, token_hash, expires_at, created_at)
VALUES (1,SHA2('fixture',256),NOW(3) + INTERVAL 7 DAY,NOW(3));
INSERT INTO student_profiles (id,user_id,registration_number,created_at,updated_at)
VALUES (10,1,'S1',NOW(3),NOW(3)),(11,4,'S2',NOW(3),NOW(3));
INSERT INTO companies (id,recruiter_user_id,company_name,company_email,contact_phone,industry,created_at,updated_at)
VALUES (20,2,'Example','hr@example.test','1234567890','Software',NOW(3),NOW(3));
INSERT INTO drives (id,name,start_date,end_date,created_by,created_at,updated_at)
VALUES (30,'Campus',CURRENT_DATE,CURRENT_DATE,3,NOW(3),NOW(3));
INSERT INTO job_postings (id,company_id,drive_id,title,job_role,description,employment_type,location,application_deadline,created_at,updated_at)
VALUES (40,20,30,'Developer','Engineer','Build software','FULL_TIME','Campus',NOW(3) + INTERVAL 1 DAY,NOW(3),NOW(3));
INSERT INTO job_eligible_departments SELECT 40,id FROM departments WHERE code='CSE';
INSERT INTO resumes (id,student_id,original_file_name,storage_key,content_type,size_bytes,is_default,uploaded_at)
VALUES (50,10,'one.pdf','one','application/pdf',1024,true,NOW(3)),
       (51,10,'two.pdf','two','application/pdf',2048,false,NOW(3)),
       (52,11,'three.pdf','three','application/pdf',1024,true,NOW(3));
INSERT INTO applications (id,student_id,job_id,resume_id,applied_at,updated_at)
VALUES (60,10,40,50,NOW(3),NOW(3));
INSERT INTO application_status_history (application_id,to_status,changed_by,changed_at)
VALUES (60,'APPLIED',1,NOW(3));
INSERT INTO interviews (id,application_id,round_number,round_name,scheduled_at,mode,meeting_link,created_by,created_at,updated_at)
VALUES (70,60,1,'Round one',NOW(3),'ONLINE','https://example.test/meeting',2,NOW(3),NOW(3));
INSERT INTO notifications (user_id,type,message,related_type,related_id,created_at)
VALUES (1,'INTERVIEW_SCHEDULED','Interview scheduled','INTERVIEW',70,NOW(3));
