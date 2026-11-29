"""Allow RESET purpose on user_auth_challenges.

Revision ID: 20261130_0009
Revises: 20261126_0008
Create Date: 2026-11-30

Expands ck_user_auth_challenges_purpose. No new table.
password_reset_tokens is unchanged.
"""
from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa


revision: str = "20261130_0009"
down_revision: Union[str, Sequence[str], None] = "20261126_0008"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None

_NAME = "ck_user_auth_challenges_purpose"
_RESET = "purpose IN ('REGISTER', 'LOGIN', 'RESET')"
_LOGIN = "purpose IN ('REGISTER', 'LOGIN')"


def _replace(sql: str) -> None:
    bind = op.get_bind()
    if bind.dialect.name == "sqlite":
        with op.batch_alter_table("user_auth_challenges", recreate="always") as batch:
            batch.drop_constraint(_NAME, type_="check")
            batch.create_check_constraint(_NAME, sql)
        return
    op.drop_constraint(_NAME, "user_auth_challenges", type_="check")
    op.create_check_constraint(_NAME, "user_auth_challenges", sql)


def upgrade() -> None:
    _replace(_RESET)


def downgrade() -> None:
    bind = op.get_bind()
    resets = bind.execute(
        sa.text("SELECT COUNT(*) FROM user_auth_challenges WHERE purpose = 'RESET'")
    ).scalar()
    if resets:
        raise RuntimeError(
            "Cannot restore REGISTER/LOGIN purpose check: "
            f"{resets} RESET challenge row(s) exist."
        )
    _replace(_LOGIN)
