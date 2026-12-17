package com.pdftech.pdf_tech.engine.client;

import com.pdftech.pdf_tech.engine.client.ISession;
import com.pdftech.pdf_tech.engine.client.JobResult;
import com.pdftech.pdf_tech.engine.contract.PageSize;

// L'écouteur d'une session, dans le processus principal : un par ouverture. C'est aussi le jeton du client (D-062,
// B2) : `:pdf` voit sa mort, et ferme la session. `oneway` : `:pdf` n'attend jamais l'appli, et le Binder livre les
// appels dans l'ordre où ils sont partis.
oneway interface ISessionListener {
    // La session est ouverte, servie par `session` ; le nombre de pages et la taille de la première sont ceux de
    // PdfRenderer.
    void opened(ISession session, int pages, in PageSize firstPage);
    // L'ouverture a fini sans session : refusée, en échec ou annulée. Le dernier appel.
    void notOpened(in JobResult result);
    // La session fermée, `:pdf` a rendu ce qu'elle tenait : son espace de travail est à l'appli. Le dernier appel.
    void released();
}
