package com.pdftech.pdf_tech.engine.client;

import com.pdftech.pdf_tech.engine.client.InputReply;

// La source des entrées d'une tâche, dans le processus principal (docs/03-ARCHITECTURE.md §3) : `:pdf` lui demande
// chaque entrée au moment de la lire, et reçoit un descripteur qu'il ne fait que lire, ou ce qui empêche de l'ouvrir.
interface IInputSource {
    InputReply open(int index);
}
