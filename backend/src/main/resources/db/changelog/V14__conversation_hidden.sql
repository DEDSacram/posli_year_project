-- V14__conversation_hidden.sql — moderace chatu: skrytí konverzace místo mazání
--
-- Moderátor rozhodnutím "remove" u hlášení typu chat nastaví hidden_at;
-- obsah zpráv zůstává v DB pro důkazní/auditní účely, ale API konverzaci
-- účastníkům nezobrazí (seznam ji filtruje, historie vrací 404, posílání 409).
ALTER TABLE conversations ADD COLUMN hidden_at TIMESTAMPTZ;
