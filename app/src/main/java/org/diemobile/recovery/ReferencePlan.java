// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile.recovery;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Orders candidates using observed metadata. Unknown fields never become matches.
 * Ranking is scheduling only, not proof that a reference can repair an input. */
public final class ReferencePlan {
    public static final class Facts {
        public final String codec, configHash, camera, audioCodec;
        public final Integer width,height;
        public Facts(String codec,String configHash,String camera,String audioCodec,Integer width,Integer height) {
            this.codec=codec; this.configHash=configHash; this.camera=camera; this.audioCodec=audioCodec;
            this.width=width; this.height=height;
        }
    }
    public static final class Candidate {
        public final String id; public final Facts facts;
        public Candidate(String id,Facts facts) { this.id=Objects.requireNonNull(id); this.facts=Objects.requireNonNull(facts); }
    }
    public static final class Ranked {
        public final Candidate candidate; public final int score;
        public final List<String> reasons;
        Ranked(Candidate candidate,int score,List<String> reasons) {
            this.candidate=candidate; this.score=score; this.reasons=Collections.unmodifiableList(new ArrayList<>(reasons));
        }
    }
    private static int compare(String field,Object target,Object candidate,int weight,List<String> reasons) {
        if(target==null||candidate==null) { reasons.add(field+": unknown"); return 0; }
        boolean match=target.equals(candidate);
        reasons.add(field+(match?": match":": mismatch"));
        return match?weight:-weight;
    }
    public static List<Ranked> rank(Facts target,List<Candidate> candidates) {
        Objects.requireNonNull(target); List<Ranked> result=new ArrayList<>();
        for(Candidate c:candidates) {
            List<String> why=new ArrayList<>(); Facts f=c.facts;
            int score=compare("video codec",target.codec,f.codec,40,why)
                +compare("codec configuration hash",target.configHash,f.configHash,60,why)
                +compare("camera identity",target.camera,f.camera,10,why)
                +compare("audio codec",target.audioCodec,f.audioCodec,8,why)
                +compare("width",target.width,f.width,6,why)
                +compare("height",target.height,f.height,6,why);
            result.add(new Ranked(c,score,why));
        }
        // Java stable sort preserves user ordering for equally supported hypotheses.
        result.sort(Comparator.comparingInt((Ranked r)->r.score).reversed());
        return Collections.unmodifiableList(result);
    }
    private ReferencePlan() {}
}
