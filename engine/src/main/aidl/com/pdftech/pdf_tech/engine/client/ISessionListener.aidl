package com.pdftech.pdf_tech.engine.client;

import com.pdftech.pdf_tech.engine.client.ISession;
import com.pdftech.pdf_tech.engine.client.JobResult;
import com.pdftech.pdf_tech.engine.contract.PageSize;

// L'écouteur d'une session, dans le processus principal : un par ouverture. C'est aussi le jeton du client (D-062,
// B2) : `:pdf` voit sa mort, et ferme la session. `oneway` : `:pdf` n'attend jamais l'appli, et le Binder livre les
// appels dans l'ordre où ils sont partis.
oneway interface ISessionListener {
    // La session est ouverte, servie par `session` ; le nombre de pages et la taille de la première sont ceux de
    // PdfRenderer. `hidesRevisions` : ce PdfRenderer peut montrer l'état d'avant de certaines pages (D-062, B.5).
    void opened(ISession session, int pages, in PageSize firstPage, boolean hidesRevisions);
    // L'ouverture a fini sans session : refusée, en échec ou annulée. Le dernier appel.
    void notOpened(in JobResult result);
    // L'analyse a fini, le document lu (D-062, B.4). Elle, ou `renderOnly`, une fois, entre `opened` et `released`.
    void analysed();
    // La session n'est ouverte que pour le rendu : `reason` est le rang d'un `RenderOnlyReason` (`SessionWire.kt`).
    void renderOnly(int reason);
    // Le tas de `:pdf` s'est épuisé pendant l'analyse (B.4, point 10), à la place de son issue, ou pendant une tâche
    // (D.2.3), que la session soit encore ouverte ou non : le client arrête `:pdf`.
    void exhausted();
    // L'original que lit la session a changé depuis son ouverture (« Précisions de C », C.1, point 4) : `:pdf` la perd,
    // et la libère. Une fois au plus, avant `released`.
    void originalChanged();
    // La session fermée, `:pdf` a rendu ce qu'elle tenait : son espace de travail est à l'appli. Le dernier appel.
    void released();
}
