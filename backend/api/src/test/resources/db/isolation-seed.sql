-- Seed from blueprint Appendix B "Isolation test" (p.152): one user, two projects, one chunk + embedding in project 1,
-- one finding in project 2.
INSERT INTO users(id,email,password_hash,display_name) VALUES ('00000000-0000-0000-0000-000000000001','a@example.org','x','A');
INSERT INTO projects(id,owner_id,name) VALUES
  ('10000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000001','P1'),
  ('10000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000001','P2');
INSERT INTO documents(id,project_id,uploaded_by,filename) VALUES
  ('20000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000001','a.pdf');
INSERT INTO document_versions(id,project_id,document_id,version_no,object_key,sha256,size_bytes,mime_type) VALUES
  ('30000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000001','20000000-0000-0000-0000-000000000001',1,'k',repeat('a',64),10,'application/pdf');
INSERT INTO document_chunks(id,project_id,document_version_id,ordinal,chunk_type,page_start,page_end,content,token_count) VALUES
  ('40000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000001','30000000-0000-0000-0000-000000000001',0,'TEXT',1,1,'transformer models reduce error on crop disease classification',9);
INSERT INTO chunk_embeddings(chunk_id,project_id,embedding_model,embedding) VALUES
  ('40000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000001','m',array_fill(0.1,ARRAY[1024])::vector);
INSERT INTO research_findings(id,project_id,created_by_user_id,finding_type,category,statement) VALUES
  ('50000000-0000-0000-0000-000000000002','10000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000001','UNVERIFIED','x','y');
