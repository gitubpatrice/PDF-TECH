package com.pdftech.pdf_tech.engine.client;

import com.pdftech.pdf_tech.engine.client.RenderReply;
import com.pdftech.pdf_tech.engine.contract.PageFrame;

// Une session de `:pdf`, vue du processus principal (D-062, B2) : le binder que reçoit `ISessionListener.opened`.
// Il ne sert que les processus de cette appli. Ses appels ne lèvent jamais : ce qui les empêche est dans la réponse.
interface ISession {
    // Rend la page `page` (de 0) cadrée par `frame`, sous le verrou de rendu du processus (B7).
    RenderReply render(int page, in PageFrame frame);
    // Ferme la session ; sa libération suit, puis `ISessionListener.released` (B8). Idempotent.
    oneway void close();
}
