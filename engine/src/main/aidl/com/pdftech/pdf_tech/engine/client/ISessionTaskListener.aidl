package com.pdftech.pdf_tech.engine.client;

import com.pdftech.pdf_tech.engine.client.TaskEnd;
import com.pdftech.pdf_tech.engine.client.TaskPart;

// L'écouteur d'une tâche de session, dans le processus principal (D-062, D.2.3). `oneway` : `:pdf` n'attend jamais
// l'appli, et le Binder livre les appels dans l'ordre où ils sont partis.
oneway interface ISessionTaskListener {
    // Un morceau du résultat, que l'appli accuse (`ISession.acknowledge`) : quatre au plus sont en vol.
    void partial(in TaskPart part);
    // La tâche a fini. Le dernier appel.
    void finished(in TaskEnd end);
}
