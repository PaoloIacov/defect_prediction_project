package metrics;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.ConditionalExpr;
import com.github.javaparser.ast.stmt.DoStmt;
import com.github.javaparser.ast.stmt.ForStmt;
import com.github.javaparser.ast.stmt.IfStmt;
import com.github.javaparser.ast.stmt.SwitchEntry;
import com.github.javaparser.ast.stmt.WhileStmt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Motore per il calcolo delle metriche statiche basato sull'Abstract Syntax
 * Tree (AST).
 * Utilizza JavaParser per parsare il codice sorgente estratto da JGit.
 */
public class StaticMetricCalculator {
    private static final Logger logger = LoggerFactory.getLogger(StaticMetricCalculator.class);

    private StaticMetricCalculator() {
    }

    /**
     * Calcola le metriche statiche per una porzione di codice Java.
     * 
     * @param sourceCode Il sorgente completo del file *.java
     * @return un array int dove [0] = LOC, [1] = WMC, [2] = NOM, [3] = NOF, [4] = DIT
     */
    public static int[] calculateStaticMetrics(String sourceCode) {
        int loc = 0;
        int wmc = 0;
        int nom = 0;
        int nof = 0;
        int dit = 0;

        try {
            CompilationUnit cu = StaticJavaParser.parse(sourceCode);

            // 1. Calcolo LOC (Lines of Code) basato sulla lunghezza della classe principale
            // Usiamo una media pesata se ci sono più classi o prendiamo tutto il file nudo
            // come ripiego?
            // Seguiamo MantiMetrics: conteggio righe della TypeDeclaration principale o
            // lunghezza intero range.
            if (cu.getRange().isPresent()) {
                loc = cu.getRange().get().end.line - cu.getRange().get().begin.line + 1;
            } else {
                // Fallback: conteggio stringhe divise per newline
                loc = sourceCode.split("\n").length;
            }

            // 2. Calcolo WMC (McCabe Cyclomatic Complexity) e NOM (Number Of Methods)
            for (MethodDeclaration method : cu.findAll(MethodDeclaration.class)) {
                wmc += calculateCyclomatic(method);
                nom++;
            }
            
            // 3. Calcolo NOF (Number Of Fields)
            nof = cu.findAll(FieldDeclaration.class).size();

            // 4. Calcolo DIT (Depth of Inheritance Tree)
            // Senza un Symbol Solver (che richiederebbe le dipendenze compilabili),
            // il DIT calcolabile dall'AST del singolo file si limita a:
            //   0 = nessuna ereditarietà dichiarata (classe standalone)
            //   1 = estende almeno una classe (fa parte di una gerarchia)
            // Questo è lo stesso approccio usato da PMD e tool simili in modalità file-by-file.
            for (ClassOrInterfaceDeclaration cls : cu.findAll(ClassOrInterfaceDeclaration.class)) {
                if (!cls.isInterface()) {
                    dit = cls.getExtendedTypes().isEmpty() ? 0 : 1;
                    break; // Prima classe concreta trovata
                }
            }

        } catch (Exception e) {
            logger.debug(
                    "Errore nel parsing del sorgente da parte di JavaParser (sintassi non corretta o incompleta). Uso metriche di fallback (es. String Split).");
            // Fallback base sui LOC nudi se il parser fallisce a costruire l'AST
            loc = sourceCode.split("\n").length;
            wmc = 0;
            nom = 0;
            nof = 0;
            dit = 0;
        }

        return new int[] { loc, wmc, nom, nof, dit };
    }

    /**
     * La complessità ciclomatica di base è 1 per metodo. Più cicli ed IF aggiungono
     * 1 ciascuno.
     */
    private static int calculateCyclomatic(Node node) {
        int decisions = node.findAll(IfStmt.class).size()
                + node.findAll(ForStmt.class).size()
                + node.findAll(WhileStmt.class).size()
                + node.findAll(DoStmt.class).size()
                + node.findAll(SwitchEntry.class).size()
                + node.findAll(ConditionalExpr.class).size();
        return decisions + 1;
    }
}
