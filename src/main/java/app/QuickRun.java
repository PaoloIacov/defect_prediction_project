package app;

import config.Configuration;
import weka.core.Instances;

public class QuickRun {
    public static void main(String[] args) throws Exception {
        System.out.println("Avvio QuickRun per WhatIfPredictor...");
        Instances arffDataset = new weka.core.converters.ConverterUtils.DataSource(Configuration.ARFF_OUTPUT_PATH).getDataSet();
        if (arffDataset.classIndex() == -1) {
            arffDataset.setClassIndex(arffDataset.numAttributes() - 1);
        }
        weka.WhatIfPredictor.runWhatIfAnalysis(arffDataset, "output/whatif_results.csv");
        weka.FeatureAnalyzer.analyzeFeatures(arffDataset, "output/dataset_manipulation_stats.csv");
        System.out.println("Completato!");
    }
}
