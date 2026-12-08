package com.pdftech.pdf_tech.engine.client;

import com.pdftech.pdf_tech.engine.client.JobResult;

// L'écouteur d'une tâche, dans le processus principal : un par tâche. `oneway` : `:pdf` n'attend jamais l'appli, et
// le Binder livre les appels dans l'ordre où ils sont partis, `finished` toujours le dernier.
oneway interface IJobListener {
    void progress(int done, int total);

    void finished(in JobResult result);
}
