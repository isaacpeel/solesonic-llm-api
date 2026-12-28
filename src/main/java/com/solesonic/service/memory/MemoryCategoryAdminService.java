package com.solesonic.service.memory;

import com.solesonic.model.memory.MemoryCategoryPath;
import com.solesonic.model.memory.MemoryCategorySummary;
import com.solesonic.repository.memory.MemoryCategoryRepository;
import com.solesonic.repository.memory.MemoryCategoryRepository.StoredCategory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Set;

/**
 * The categories of every user's memories, for the {@code izzy-bot-admin} group. The controller holds
 * the gate; nothing else may call this.
 * <p>
 * A change moves memories between categories and touches nothing else about them. Each runs in one
 * transaction, so a refusal part way through leaves everything as it was.
 */
@Service
public class MemoryCategoryAdminService {
    private final MemoryCategoryRepository memoryCategoryRepository;

    public MemoryCategoryAdminService(MemoryCategoryRepository memoryCategoryRepository) {
        this.memoryCategoryRepository = memoryCategoryRepository;
    }

    @Transactional(readOnly = true)
    public List<MemoryCategorySummary> list() {
        return memoryCategoryRepository.findAll();
    }

    /**
     * Adds a category no memory has yet; from then on the model is offered it for every user.
     */
    @Transactional
    public MemoryCategorySummary add(String path) {
        String added = requirePath(path);

        memoryCategoryRepository.lockForChange();

        if (memoryCategoryRepository.exists(added)) {
            throw refused(HttpStatus.CONFLICT, "The category '" + added + "' already exists");
        }

        memoryCategoryRepository.addAdminPath(added);

        return new MemoryCategorySummary(added, Set.of(), true);
    }

    /**
     * Renames a group to a path nothing uses. Administrators' categories stay administrators'.
     *
     * @return how many memories were changed
     */
    @Transactional
    public int rename(String from, String to) {
        Move move = requireMove(from, to);

        memoryCategoryRepository.lockForChange();
        requireKnown(move.from());

        if (memoryCategoryRepository.exists(move.to())) {
            throw refused(HttpStatus.CONFLICT,
                    "The category '" + move.to() + "' already exists. To combine the two, merge them instead");
        }

        return apply(move, true);
    }

    /**
     * Moves a group into another that exists. What an administrator added stays theirs only when the
     * target is too: otherwise a name taken from one user's memories would be offered to everyone.
     *
     * @return how many memories were changed
     */
    @Transactional
    public int merge(String from, String to) {
        Move move = requireMove(from, to);

        memoryCategoryRepository.lockForChange();
        requireKnown(move.from());
        requireKnown(move.to());

        return apply(move, memoryCategoryRepository.isAdminPath(move.to()));
    }

    /**
     * The whole group is taken out before any of it is put back. Merging {@code a.a} into {@code a}
     * moves {@code a.a.a} to {@code a.a}, which deleting afterwards would remove.
     */
    private int apply(Move move, boolean keepAdminPaths) {
        List<StoredCategory> moved = memoryCategoryRepository.removeGroup(move.from())
                .stream()
                .map(category -> new StoredCategory(category.memoryId(), category.userId(), moved(category.path(), move)))
                .toList();

        List<String> movedAdminPaths = memoryCategoryRepository.removeAdminGroup(move.from())
                .stream()
                .filter(_ -> keepAdminPaths)
                .map(path -> moved(path, move))
                .toList();

        moved.forEach(memoryCategoryRepository::insert);
        movedAdminPaths.forEach(memoryCategoryRepository::addAdminPath);

        return (int) moved.stream().map(StoredCategory::memoryId).distinct().count();
    }

    private static String moved(String path, Move move) {
        String target = MemoryCategoryPath.move(path, move.from(), move.to());

        if (MemoryCategoryPath.normalize(target).filter(target::equals).isEmpty()) {
            throw refused(HttpStatus.BAD_REQUEST,
                    "'" + path + "' would become '" + target + "'. " + MemoryCategoryPath.RULE);
        }

        return target;
    }

    private static Move requireMove(String from, String to) {
        Move move = new Move(requirePath(from), requirePath(to));

        if (MemoryCategoryPath.covers(move.from(), move.to())) {
            throw refused(HttpStatus.BAD_REQUEST,
                    "A category cannot be moved into itself or into something under it");
        }

        return move;
    }

    private static String requirePath(String path) {
        return MemoryCategoryPath.normalize(path)
                .orElseThrow(() -> refused(HttpStatus.BAD_REQUEST, MemoryCategoryPath.RULE));
    }

    private void requireKnown(String group) {
        if (!memoryCategoryRepository.exists(group)) {
            throw refused(HttpStatus.NOT_FOUND, "There is no category '" + group + "'");
        }
    }

    private static ResponseStatusException refused(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }

    private record Move(String from, String to) {
    }
}
