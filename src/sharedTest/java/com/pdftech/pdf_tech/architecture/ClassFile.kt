package com.pdftech.pdf_tech.architecture

import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * Ce qu'une classe compilée nomme (D-064, A2) : le test d'architecture juge le bytecode, qui voit à travers un import
 * renommé, un nom complet, une propriété Kotlin qui est un appel, une référence de méthode.
 *
 * Les noms sont ceux de Java, à points : `java.io.File`, `Outer$Inner`.
 */
class ClassFile(
    val name: String,
    /** Le fichier source, sans son dossier ; nul si le compilateur ne l'a pas écrit. */
    val source: String?,
    /** Les classes nommées, jusque dans un descripteur ou une signature ; la classe elle-même n'en est pas. */
    val classes: Set<String>,
    /**
     * Les membres appelés ou lus : `java.io.File.<init>`, `java.lang.System.out`. Un membre hérité porte le nom de la classe
     * elle-même (`MainActivity.getContentResolver`) : les siens en sont donc aussi.
     */
    val members: Set<String>,
    /** Les chaînes constantes. */
    val strings: Set<String>,
) {
    /** La classe de premier niveau qui la contient : elle-même, ou celle d'une classe imbriquée ou d'une lambda. */
    val outer: String get() = name.substringBefore('$')

    /** Vrai d'une classe écrite par un outil, Hilt ou AIDL : nos sources sont en Kotlin. */
    val isFromJava: Boolean get() = source?.endsWith(".java") == true

    /** Vrai d'une classe `R`, la nôtre ou celle d'une bibliothèque : AGP les range avec les classes de l'appli. */
    val isResources: Boolean get() = outer.substringAfterLast('.') == PackageMap.R

    companion object {
        /** Une classe citée dans un descripteur (`(Ljava/io/File;)V`) ou une signature générique (`Ljava/util/List<…>;`). */
        private val DESCRIBED = Regex("""L([\w$/-]+)[;<]""")

        /**
         * Les classes compilées à côté de chacune de [known], dossier ou archive : trouvées par ce que le test charge, et
         * non par un chemin de build, qu'une montée d'AGP déplacerait sans rien faire échouer.
         */
        fun compiledWith(vararg known: Class<*>): List<ClassFile> = known
            .map { File(it.protectionDomain.codeSource.location.toURI()) }
            .distinct()
            .flatMap { if (it.isDirectory) inFolder(it) else inArchive(it) }

        /**
         * Les classes du paquet de [known], les fautives : le reste des tests n'en est pas, à commencer par la liste des
         * règles, où chaque chaîne interdite se montrerait elle-même.
         */
        fun besides(known: Class<*>): List<ClassFile> =
            compiledWith(known).filter { it.name.substringBeforeLast('.') == known.name.substringBeforeLast('.') }

        private fun inFolder(folder: File): List<ClassFile> = folder.walkTopDown()
            .filter { it.extension == "class" }
            .map { file -> file.inputStream().use(::read) }
            .toList()

        fun inArchive(archive: File): List<ClassFile> = ZipFile(archive).use { zip ->
            zip.entries().asSequence()
                .filter { it.name.endsWith(".class") }
                .map { entry -> zip.getInputStream(entry).use(::read) }
                .toList()
        }

        fun read(stream: InputStream): ClassFile {
            val data = DataInputStream(stream.buffered())
            data.skipFully(MAGIC_AND_VERSION)
            val constants = ConstantTable(data)
            data.skipFully(ACCESS)
            val name = constants.className(data.readUnsignedShort())
            data.skipFully(SUPERCLASS)
            data.skipFully(data.readUnsignedShort() * INDEX)
            repeat(FIELDS_THEN_METHODS) { data.skipMembers() }
            val described = constants.texts.flatMap { text -> DESCRIBED.findAll(text).map { it.groupValues[1].dotted() } }
            return ClassFile(
                name = name,
                source = data.sourceFile(constants),
                classes = (constants.classNames + described).toSet() - name,
                members = constants.memberNames.toSet(),
                strings = constants.strings.toSet(),
            )
        }

        private const val MAGIC_AND_VERSION = 8
        private const val ACCESS = 2
        private const val SUPERCLASS = 2
        private const val INDEX = 2
        private const val FIELDS_THEN_METHODS = 2
        private const val MEMBER_HEAD = 6

        private fun DataInputStream.skipMembers() = repeat(readUnsignedShort()) {
            skipFully(MEMBER_HEAD)
            repeat(readUnsignedShort()) {
                skipFully(INDEX)
                skipFully(readInt())
            }
        }

        private fun DataInputStream.sourceFile(constants: ConstantTable): String? {
            repeat(readUnsignedShort()) {
                val attribute = constants.text(readUnsignedShort())
                val length = readInt()
                if (attribute == "SourceFile") return constants.text(readUnsignedShort())
                skipFully(length)
            }
            return null
        }
    }
}

private fun String.dotted() = replace('/', '.')

/** `skipBytes` peut s'arrêter avant : on lirait alors n'importe quoi. */
private fun DataInputStream.skipFully(count: Int) = readFully(ByteArray(count))

/** La table des constantes d'une classe (JVMS §4.4) : ce que la classe nomme y est, et nulle part ailleurs. */
private class ConstantTable(data: DataInputStream) {
    /** Une entrée qui en désigne une ou deux autres. */
    private class Link(val tag: Int, val first: Int, val second: Int = 0)

    private val textAt = mutableMapOf<Int, String>()
    private val linkAt = mutableMapOf<Int, Link>()

    init {
        val count = data.readUnsignedShort()
        var index = 1
        while (index < count) index += data.readEntry(index)
    }

    val texts: Collection<String> get() = textAt.values

    val strings: List<String> get() = links(STRING).map { text(it.first) }

    /** Un tableau se nomme par son descripteur, lu avec les autres. */
    val classNames: List<String> get() = links(CLASS)
        .map { text(it.first) }
        .filterNot { it.startsWith("[") }
        .map { it.dotted() }

    val memberNames: List<String> get() = links(FIELD, METHOD, INTERFACE_METHOD).map { member ->
        "${className(member.first)}.${text(linkAt.getValue(member.second).first)}"
    }

    fun text(index: Int): String = textAt.getValue(index)

    fun className(index: Int): String = text(linkAt.getValue(index).first).dotted()

    private fun links(vararg tags: Int) = linkAt.values.filter { it.tag in tags }

    /** Lit l'entrée [index] ; rend le nombre de places qu'elle prend. */
    private fun DataInputStream.readEntry(index: Int): Int {
        when (val tag = readUnsignedByte()) {
            UTF8 -> textAt[index] = readUTF()
            CLASS, STRING, METHOD_TYPE, MODULE, PACKAGE -> linkAt[index] = Link(tag, readUnsignedShort())
            FIELD, METHOD, INTERFACE_METHOD, NAME_AND_TYPE, DYNAMIC, INVOKE_DYNAMIC ->
                linkAt[index] = Link(tag, readUnsignedShort(), readUnsignedShort())
            INTEGER, FLOAT -> readInt()
            METHOD_HANDLE -> skipFully(METHOD_HANDLE_SIZE)
            LONG, DOUBLE -> {
                readLong()
                return 2
            }
            else -> error("constante inconnue : $tag")
        }
        return 1
    }

    private companion object {
        const val UTF8 = 1
        const val INTEGER = 3
        const val FLOAT = 4
        const val LONG = 5
        const val DOUBLE = 6
        const val CLASS = 7
        const val STRING = 8
        const val FIELD = 9
        const val METHOD = 10
        const val INTERFACE_METHOD = 11
        const val NAME_AND_TYPE = 12
        const val METHOD_HANDLE = 15
        const val METHOD_TYPE = 16
        const val DYNAMIC = 17
        const val INVOKE_DYNAMIC = 18
        const val MODULE = 19
        const val PACKAGE = 20
        const val METHOD_HANDLE_SIZE = 3
    }
}
