package com.alphabetas.bot.oblenergo.model;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import javax.persistence.*;

@Table(name = "current_data")
@Entity
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class CurrentDate {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // the date on today's page (/shutdowns/)
    private String date;

    // the date on the next day's page (?next), or null while the site has none
    private String nextDate;

    // true while the site shows emergency outages instead of the schedule; null (old rows) means false
    private Boolean emergency;

    public CurrentDate(String date) {
        this.date = date;
    }
}
