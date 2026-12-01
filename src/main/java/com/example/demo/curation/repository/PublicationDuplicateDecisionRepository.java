package com.example.demo.curation.repository;

import com.example.demo.curation.model.PublicationDuplicateDecision;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.stereotype.Repository;

/**
 * Repositori MongoDB per persistir les decisions de deduplicació de publicacions.
 */
@Repository
public interface PublicationDuplicateDecisionRepository extends MongoRepository<PublicationDuplicateDecision, String> {
}
