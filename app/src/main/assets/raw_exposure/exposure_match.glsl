// aggregate_targets writes the first seven words. The solver owns the eighth.
struct ExposureMatch {
    uint primaryTarget;
    uint details[6];
    float solvedTet;
};
