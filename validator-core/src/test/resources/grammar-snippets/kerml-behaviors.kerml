// KerML successions with no 'first' (in a .sysml file these are syntax errors, so they are covered here)
package KermlBehaviors {
    behavior Shine {
        step warmUp;
        step sweep;
        step rest;
        succession warmUp then sweep;
        succession after first sweep then rest;
        succession first warmUp then rest;
    }
}
