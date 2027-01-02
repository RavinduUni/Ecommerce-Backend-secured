ALTER TABLE user_entity ADD COLUMN idp_subject VARCHAR(255);
ALTER TABLE user_entity ADD CONSTRAINT uk_user_entity_idp_subject UNIQUE (idp_subject);