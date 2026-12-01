package geschaeftsfuehrer.skill;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class SkillStore {

    private static final String SELECT = "select id, name, description, instructions, model from skill";

    private final JdbcClient jdbc;

    SkillStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Skill> skills() {
        return jdbc.sql(SELECT + " order by name").query(Skill.class).list();
    }

    public Optional<Skill> skill(long id) {
        return jdbc.sql(SELECT + " where id = ?").param(id).query(Skill.class).optional();
    }

    /** False when another skill already has the name. */
    public boolean create(SkillForm skill) {
        return jdbc.sql("insert into skill (name, description, instructions, model) values (?, ?, ?, ?)"
                        + " on conflict do nothing")
                .params(skill.name(), skill.description(), skill.instructions(), skill.modelOrNull())
                .update() == 1;
    }

    /** False when another skill already has the name. */
    public boolean update(long id, SkillForm skill) {
        return jdbc.sql("update or ignore skill set name = ?, description = ?, instructions = ?, model = ? where id = ?")
                .params(skill.name(), skill.description(), skill.instructions(), skill.modelOrNull(), id)
                .update() == 1;
    }

    public void delete(long id) {
        jdbc.sql("delete from skill where id = ?").param(id).update();
    }
}
