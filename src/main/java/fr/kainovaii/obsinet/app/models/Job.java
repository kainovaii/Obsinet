package fr.kainovaii.obsinet.app.models;

import com.obsidian.core.database.orm.model.Model;
import com.obsidian.core.database.orm.model.Table;

@Table("jobs")
public class Job extends Model
{
    public Long getId() { return getLong("id"); }
    public String getTitle() { return getString("title"); }
    public String getLog() { return getString("log"); }
    public boolean isOk() { return "DONE".equals(getString("status")); }
}
