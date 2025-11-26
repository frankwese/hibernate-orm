/*
 * SPDX-License-Identifier: Apache-2.0
 * Copyright Red Hat Inc. and Hibernate Authors
 */
package org.hibernate.community.dialect;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.lang.reflect.Method;
import java.sql.PreparedStatement;

import org.hibernate.cfg.AvailableSettings;
import org.hibernate.dialect.H2Dialect;
import org.hibernate.engine.jdbc.dialect.spi.DialectResolutionInfo;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.sql.ast.SqlAstTranslator;
import org.hibernate.sql.ast.SqlAstTranslatorFactory;
import org.hibernate.sql.ast.spi.StandardSqlAstTranslatorFactory;
import org.hibernate.sql.ast.tree.Statement;
import org.hibernate.sql.exec.spi.JdbcOperation;

import org.hibernate.testing.jdbc.SQLStatementInspector;
import org.hibernate.testing.orm.junit.DomainModel;
import org.hibernate.testing.orm.junit.ServiceRegistry;
import org.hibernate.testing.orm.junit.SessionFactory;
import org.hibernate.testing.orm.junit.SessionFactoryScope;
import org.hibernate.testing.orm.junit.SettingProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that the MaxDBSqlAstTranslator renders a combined "limit ?, ?" clause
 * (offset, fetch) instead of separate "limit ? offset ?" when both offset and fetch are used.
 */
@DomainModel(annotatedClasses = MaxDBLimitClauseRenderingTest.Book.class)
@SessionFactory(useCollectingStatementInspector = true)
@ServiceRegistry(
		settingProviders = {
				@SettingProvider(settingName = AvailableSettings.DIALECT, provider = MaxDBLimitClauseRenderingTest.TestSettingProvider.class),
				@SettingProvider(settingName = AvailableSettings.CONNECTION_PROVIDER, provider = org.hibernate.testing.orm.jdbc.PreparedStatementSpyConnectionProviderSettingProvider.class)
		}
)
class MaxDBLimitClauseRenderingTest {
	private org.hibernate.testing.orm.jdbc.PreparedStatementSpyConnectionProvider connectionProvider;

	@BeforeAll
	void init(SessionFactoryScope scope) {
		connectionProvider = (org.hibernate.testing.orm.jdbc.PreparedStatementSpyConnectionProvider)
				scope.getSessionFactory().getProperties().get(AvailableSettings.CONNECTION_PROVIDER);
	}

	@Test
	void testCombinedLimitClause(SessionFactoryScope scope) {
		SQLStatementInspector statementInspector = scope.getCollectingStatementInspector();
		statementInspector.clear();

		scope.inTransaction(
				session -> {
					session.createQuery(
							"from Book b order by b.id",
							Book.class
					)
					.setFirstResult( 5 )
					.setMaxResults( 10 )
					.list();
					// we don't care about actual results here, just the generated SQL
				}
		);

		String sql = statementInspector.getSqlQueries().get( 0 ).toLowerCase( Locale.ROOT );
		assertTrue( Pattern.compile("\\slimit\\s+\\?\\s*,\\s*?").matcher(sql).find(),
				"Expected a combined 'limit ?, ?' clause (whitespace-insensitive), but got: " + sql );
		assertFalse( sql.contains( " offset " ),
				"Expected no separate 'offset' clause, but got: " + sql );
	}

	@Test
	void testCombinedLimitClauseParameterBinding(SessionFactoryScope scope) throws Exception {
		// Arrange: Clear spies to avoid schema or other statements
		connectionProvider.clear();

		scope.inTransaction(session -> {
			// Act: run a paginated query with offset and limit
			session.createQuery("from Book b order by b.id", Book.class)
					.setFirstResult(5)
					.setMaxResults(10)
					.list();
		});

		// Assert: collect calls to setInt/setLong/setObject on the first prepared statement
		final PreparedStatement ps = connectionProvider.getPreparedStatements().get(0);

		Method setInt = PreparedStatement.class.getMethod("setInt", int.class, int.class);
		Method setLong = PreparedStatement.class.getMethod("setLong", int.class, long.class);
		Method setObject = PreparedStatement.class.getMethod("setObject", int.class, Object.class);

		List<Object[]> calls = new ArrayList<>();
		calls.addAll(connectionProvider.spyContext.getCalls(setInt, ps));
		calls.addAll(connectionProvider.spyContext.getCalls(setLong, ps));
		calls.addAll(connectionProvider.spyContext.getCalls(setObject, ps));

		Map<Integer, Number> bound = new HashMap<>();
		for (Object[] args : calls) {
			int index = ((Number) args[0]).intValue();
			Object value = args[1];
			if (value instanceof Number) {
				bound.put(index, (Number) value);
			}
		}

		// Expect param 1 = offset (5), param 2 = fetch/limit (10)
		assertTrue(bound.containsKey(1), "Missing binding for parameter 1 (offset)");
		assertTrue(bound.containsKey(2), "Missing binding for parameter 2 (limit)");
		assertEquals(5, bound.get(1).intValue(), "Offset (param 1) not bound correctly");
		assertEquals(10, bound.get(2).intValue(), "Limit (param 2) not bound correctly");
	}

	@Test
	void testLimitOnlyClause(SessionFactoryScope scope) {
		SQLStatementInspector statementInspector = scope.getCollectingStatementInspector();
		statementInspector.clear();

		scope.inTransaction(
				session -> {
					session.createQuery(
							"from Book b order by b.id",
							Book.class
					)
					.setMaxResults( 10 )
					.list();
					// we don't care about actual results here, just the generated SQL
				}
		);

		String sql = statementInspector.getSqlQueries().get( 0 ).toLowerCase( Locale.ROOT );
		assertTrue( Pattern.compile("\\slimit\\s+\\?\\s*$").matcher(sql).find(),
				"Expected a simple 'limit ?' clause (whitespace-insensitive), but got: " + sql );
		assertFalse( sql.contains( " offset " ),
				"Expected no separate 'offset' clause, but got: " + sql );
	}

	@Test
	void testLimitOnlyClauseParameterBinding(SessionFactoryScope scope) throws Exception {
		connectionProvider.clear();

		scope.inTransaction(session -> {
			session.createQuery("from Book b order by b.id", Book.class)
					.setMaxResults(10)
					.list();
		});

		final PreparedStatement ps = connectionProvider.getPreparedStatements().get(0);

		Method setInt = PreparedStatement.class.getMethod("setInt", int.class, int.class);
		Method setLong = PreparedStatement.class.getMethod("setLong", int.class, long.class);
		Method setObject = PreparedStatement.class.getMethod("setObject", int.class, Object.class);

		List<Object[]> calls = new ArrayList<>();
		calls.addAll(connectionProvider.spyContext.getCalls(setInt, ps));
		calls.addAll(connectionProvider.spyContext.getCalls(setLong, ps));
		calls.addAll(connectionProvider.spyContext.getCalls(setObject, ps));

		Number value1 = null;
		for (Object[] args : calls) {
			int index = ((Number) args[0]).intValue();
			if (index == 1 && args[1] instanceof Number) {
				value1 = (Number) args[1];
				break;
			}
		}
		assertNotNull(value1 , "Missing binding for parameter 1 (limit)");
		assertEquals(10, value1.intValue(), "Limit (param 1) not bound correctly");
	}

	@Entity(name = "Book")
	public static class Book {
		@Id
		private Integer id;

		public Book() {
		}

		public Book(Integer id) {
			this.id = id;
		}
	}

	public static class TestSettingProvider implements SettingProvider.Provider<String> {
		@Override
		public String getSetting() {
			return TestDialect.class.getName();
		}
	}

	/**
	 * Use H2 as base dialect for compatibility with the in-memory database used in tests,
	 * but plug in the MaxDBSqlAstTranslator to verify its pagination rendering.
	 */
	public static class TestDialect extends H2Dialect {
		public TestDialect(DialectResolutionInfo info) {
			super( info );
		}

		public TestDialect() {
		}

		@Override
		public SqlAstTranslatorFactory getSqlAstTranslatorFactory() {
			return new StandardSqlAstTranslatorFactory() {
				@Override
				protected <T extends JdbcOperation> SqlAstTranslator<T> buildTranslator(
						SessionFactoryImplementor sessionFactory, Statement statement) {
					return new MaxDBSqlAstTranslator<>( sessionFactory, statement );
				}
			};
		}
	}
}
